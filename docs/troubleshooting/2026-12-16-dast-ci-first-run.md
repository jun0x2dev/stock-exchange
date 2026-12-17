# CI의 ZAP 점검(dast)이 처음 세 번 실패함

## 증상

로컬에서 세 번 통과한 ZAP 점검을 CI에 넣자, 원인이 다른 실패가 이어졌다. 코드와 보안 기능에는 문제가 없었고 CI 구성만의 문제였다.

| 회차 | 실패 지점 | 메시지 |
|---|---|---|
| 1 | core 기동 | `container stock-exchange-core-1 is unhealthy` (로그 없음) |
| 2 | 이미지 빌드 | Maven Central `429 Too Many Requests` |
| 3 | ZAP 기동 | `Failed to start the main proxy: java.net.BindException Address already in use` |
| 4 | 판정 | 위험도 중간 경보 HTTP Only Site 1건 |

## 원인

1. CI가 모든 비밀값을 `openssl rand -base64`로 만들었다. DB 앱 계정 비밀번호는 마이그레이션의 `CREATE ROLE ... PASSWORD`에 들어가므로 core가 영문·숫자·`_`·`-`만 받는데(`.env.example`에도 적혀 있다), base64의 `+ / =` 때문에 기동을 거부했다. 실패 시 core 로그를 남기지 않아 CI 화면만으로는 알 수 없었다.
2. compose가 core·engine·feed 이미지를 동시에 빌드했다. 세 이미지가 같은 Gradle 빌드 단계를 쓰면서 빈 캐시로 같은 의존성을 세 번 동시에 받다가 Maven Central에 거절당했다.
3. CI는 ZAP 컨테이너를 호스트 네트워크로 띄우는데, ZAP 프록시의 기본 포트 8080을 core가 쓰고 있었다. 로컬에서는 ZAP을 별도 네트워크로 띄워 드러나지 않았다.
4. CI는 `localhost`를 점검해 ZAP이 `https://` 접속을 시도했다. TLS는 범위 밖으로 정한 항목이다.

## 해결

1. 비밀번호는 `openssl rand -hex 24`, 키는 base64로 나눠 만든다. 보안 검사는 그대로 둔다. 실패하면 core 로그를 출력하는 단계를 추가했다.
2. core 이미지를 먼저 빌드해 캐시를 채운 뒤 전체를 띄운다.
3. ZAP 프록시를 8090으로 옮겼다. 8080을 다른 프로세스가 쓰는 상태에서 기본 포트는 같은 `BindException`, 8090은 정상 기동하는 것을 로컬에서 재현해 확인했다.
4. 계획 파일의 `alertFilter`로 HTTP Only Site(10106)만 위험도를 정보로 낮췄다([위협 모델](../threat-model.md) 범위 밖 항목). 경보는 보고서에 남는다.

로컬 검증이 CI 환경(호스트 네트워크, 빈 캐시, 일회용 비밀값)과 달라 생긴 문제들이다. 1번은 CI와 같은 방식으로 비밀값을 만들어 로컬에서 재현해 확인했다.

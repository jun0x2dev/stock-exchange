# 이름 없는 쿼리 파라미터가 서버 오류(500)로 응답됨

## 증상

OWASP ZAP 능동 점검 중 core 로그에 `처리하지 못한 예외`가 6번 남았다. 로그인한 상태에서 `GET /api/v1/orders?=x&accountId=4&active=true`처럼 이름이 없는 파라미터를 보내면 `500 INTERNAL_ERROR`를 받는다.

```
org.apache.tomcat.util.http.InvalidParameterException: Invalid chunk starting at byte [0] and ending at byte [1] with a value of [=] ignored
	at org.apache.tomcat.util.http.Parameters.processParameters(Parameters.java:378)
```

응답 본문에는 공통 오류 메시지만 나가 내부 정보는 새지 않았고, 조회 요청이라 돈·주식에는 영향이 없었다. 다만 클라이언트 잘못을 서버 오류로 분류해, 오류율 감시와 공격 탐지를 흐린다.

## 원인

Tomcat 11은 형식이 잘못된 쿼리 파라미터를 무시하지 않고 `InvalidParameterException`을 던진다. 파라미터를 처음 읽는 시점(컨트롤러 인자 바인딩)에 터지므로 Spring의 요청 형식 예외(`MethodArgumentTypeMismatchException` 등)가 아니라 마지막 `Exception` 처리기로 떨어졌다.

로그인하지 않은 요청은 보안 필터가 먼저 401로 끊어 파라미터를 읽지 않으므로, 인증된 점검에서만 드러났다.

## 해결

`GlobalExceptionHandler`의 형식 오류 처리 대상에 `InvalidParameterException`을 넣어 `400 INVALID_REQUEST`로 응답한다.

재발 방지: MockMvc는 Tomcat의 파라미터 파싱을 거치지 않아 재현되지 않는다. 실제 서버에 HTTP로 보내는 `SessionHttpTest.malformedQueryIsBadRequest`를 추가했고, 수정을 빼면 500으로 실패하는 것을 확인했다.

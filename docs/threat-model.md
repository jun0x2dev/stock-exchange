# 위협 모델과 공격 검증

STRIDE 항목마다 무엇으로 막았고, 막히는 것을 어떻게 확인했는지 정리한다. "검증"의 테스트는 모두 CI에서 실행되며, 실제 PostgreSQL·Kafka(Testcontainers)와 실제 HTTP 요청으로 공격자가 할 요청을 그대로 보낸다. 이 프로젝트는 로컬에서만 실행하며, 공격은 이 프로젝트의 로컬 환경에만 했다.

## 요약

| 위협 | 예시 | 대응 | 검증 |
|---|---|---|---|
| 위장 (Spoofing) | 계정 탈취, 무차별 로그인, 세션 탈취 | Argon2id, 계정별 실패 잠금, IP별 실패 제한, 세션 고정 방어, 고위험 작업 TOTP | `AccessControlTest`, `SessionHttpTest`, `RateLimitTest`, `TotpTest` |
| 변조 (Tampering) | 주문 가격 조작, 요청 재전송, 원장 직접 수정 | API 키 HMAC 서명·nonce, CSRF 토큰, 원장 INSERT 전용 권한, 감사 로그 해시 체인, 대사 | `ApiKeyTest`, `DatabaseRoleTest`, `AuditChainTest`, `ReconciliationTest`, [감사 로그 변조 실험](experiments/2026-11-25-audit-tampering.md) |
| 부인 (Repudiation) | "내가 낸 주문이 아니다" | 서버가 채우는 행위자·IP·시각의 감사 로그, 성공과 실패 모두 기록, 해시 체인 | `OrderTraceTest`, `TradingTest`(시각은 DB가 채움) |
| 정보 노출 (Information disclosure) | 남의 계좌 조회(IDOR), 오류 메시지 속 내부 정보, DB 유출 | 모든 접근에서 소유자 확인, 공통 오류 응답, 개인정보·TOTP 비밀값 암호화와 마스킹, 키 교체, 조회용 DB 역할의 컬럼 제한 | `AccessControlTest`, `RealtimeTest`, `PersonalDataTest`, `TotpTest`, `DataKeyRotationTest`, `DatabaseRoleTest`, OWASP ZAP |
| 서비스 거부 (Denial of service) | 주문 폭주, 연결 폭주 | 사용자별 주문 속도 제한, 사용자별 실시간 연결 수 제한, API 키 요청 본문 크기 제한(64KB) | `RateLimitTest`, `RealtimeTest` |
| 권한 상승 (Elevation of privilege) | 고객의 관리 기능 사용, 운영자의 자기 승인 | 역할별 경로 권한, 요청자·승인자 분리와 DB `CHECK`, 앱 DB 계정의 권한 최소화 | `AdjustmentTest`, `ApiKeyTest`, `ReconciliationTest`, `DatabaseRoleTest` |

동적 점검: OWASP ZAP으로 로그인한 상태에서 화면과 API를 능동 점검한다. CI의 `dast` 작업이 매일 밤과 수동 실행 때 돌고(약 30분이라 푸시마다 돌리지 않는다), 위험도 중간 이상 경보나 처리하지 못한 예외가 있으면 실패한다([실행 기록](experiments/2026-12-10-zap-scan.md)).

## 항목별 공격과 결과

### 위장

| 공격 | 결과 | 테스트 |
|---|---|---|
| 한 계정에 비밀번호를 5번 틀림 | 15분 잠금. 맞는 비밀번호, 없는 아이디와 같은 응답이라 계정 존재를 알 수 없다 | `AccessControlTest` 다섯 번 틀리면 잠기고… |
| 한 IP에서 계정마다 4번씩 돌아가며 20번 시도(잠금 회피) | 21번째는 맞는 비밀번호여도 429, 다른 IP는 정상 | `RateLimitTest` 한 IP에서 여러 계정에… |
| 공격자가 정한 세션 ID로 로그인 유도(세션 고정) | 로그인할 때 세션 ID를 새로 발급 | `SessionHttpTest` 공격자가 미리 정한 세션 ID를… |
| 스크립트로 세션 쿠키 탈취(XSS) | `HttpOnly`, `Secure`, `SameSite=Strict`, CSP | `SessionHttpTest`, E2E |
| 세션만 훔쳐 API 키 발급·정정 승인 | 인증 앱 코드가 없으면 거부. 코드 재사용·추측(5번) 막힘 | `TotpTest`, `AdjustmentTest` |

### 변조

| 공격 | 결과 | 테스트 |
|---|---|---|
| 서명한 요청의 본문·경로·쿼리·메서드를 바꿈 | 401 | `ApiKeyTest` 본문, 경로, 쿼리, 메서드를… |
| 가로챈 요청을 다시 보냄, 같은 요청을 동시에 보냄 | 한 번만 처리 | `ApiKeyTest` 같은 요청을 다시…, 동시에… |
| 다른 사이트에서 사용자 대신 주문(CSRF) | CSRF 토큰이 없으면 403 | `AccessControlTest` CSRF 토큰이 없으면… |
| 앱 DB 계정으로 원장·체결·감사 로그 수정·삭제 | 권한 없음 | `DatabaseRoleTest` 원장, 체결, 감사 로그… |
| DB 관리자가 트리거를 끄고 감사 로그를 고치거나 지움 | 해시 체인 검증에서 탐지 | `AuditChainTest`, [실험](experiments/2026-11-25-audit-tampering.md) |
| DB에서 잔고를 직접 바꿈 | 대사에서 어긋난 계좌를 찾음 | `ReconciliationTest` |

### 부인

| 상황 | 결과 | 테스트 |
|---|---|---|
| 주문 1건의 출처 | 행위자와 IP는 서버가 세션·접속 정보에서 채운다. 주문 → 체결 → 원장이 이어지고, 기록은 해시 체인에 들어간다 | `OrderTraceTest` |
| 남의 주문 취소 시도 | 시도한 사람과 IP가 실패로 남는다 | `OrderTraceTest` |
| 시각 조작 | 주문·체결·원장·감사 로그 시각은 앱이 아니라 DB가 채운다 | `TradingTest` 주문, 체결, 원장, 감사 로그의 시각은… |

### 정보 노출

| 공격 | 결과 | 테스트 |
|---|---|---|
| 계좌·주문 ID를 바꿔 남의 것 조회·변경(IDOR) | 404. 존재 여부도 알 수 없다 | `AccessControlTest` 다른 사람의 계좌는…, 다른 사람의 주문은… |
| API 키로 남의 계좌 접근 | 404 | `ApiKeyTest` 서명이 틀리면… |
| 실시간 연결로 남의 주문 알림 받기 | 받지 않는다 | `RealtimeTest` 내 주문이 바뀌면… |
| 잘못된 요청으로 내부 정보 끌어내기 | 공통 오류 응답, 입력값을 되돌려 주지 않음 | `AccessControlTest` 잘못된 요청은 400으로…, `SessionHttpTest` 이름 없는 쿼리 파라미터는… |
| DB 백업·조회 계정 유출 | 비밀번호는 Argon2id, 연락처와 TOTP 비밀값은 AES-256-GCM(행마다 주인에 묶음), 조회용 역할은 해시·암호문 컬럼을 볼 수 없음 | `PersonalDataTest`, `TotpTest`, `DatabaseRoleTest` |
| 응답·로그로 개인정보 끌어내기 | 연락처는 가린 값만 응답, 로그·감사 로그에 남기지 않음, API 키로는 내 정보 접근 불가 | `PersonalDataTest` |
| 키 유출 뒤 교체 | 데이터 키는 작업자가 새 키로 옮기고, 옛 키를 일찍 지우면 기동 거부. 감사 로그는 칸마다 키 버전을 남겨 교체 뒤에도 검증 | `DataKeyRotationTest`, `AuditKeyRotationTest` |

### 서비스 거부

| 공격 | 결과 | 테스트 |
|---|---|---|
| 한 사용자가 주문·취소 요청을 쏟아냄 | 순간 20건 뒤로는 초당 10건만 받고 429, 다른 사용자는 영향 없음 | `RateLimitTest` 한 사용자가 주문 요청을… |
| 실시간 연결을 여러 개 엶 | 사용자당 5개까지 | `RealtimeTest` 화면에서 보낸 메시지는… |

### 권한 상승

| 공격 | 결과 | 테스트 |
|---|---|---|
| 고객·승인자·감사 담당자가 정정 요청, 다른 역할이 승인 | 403, 감사 로그에 남음 | `AdjustmentTest` 역할마다 정해진 일만… |
| 운영자가 자기 요청을 승인 | 서비스와 DB `CHECK`가 각각 막음 | `AdjustmentTest` 요청한 사람은 승인할 수 없고… |
| API 키로 관리 기능·키 관리 사용 | 403 | `ApiKeyTest` 서명이 틀리면… |
| 앱 DB 계정으로 역할 변경·테이블 생성·`SET ROLE` | 권한 없음 | `DatabaseRoleTest` |

## 범위 밖과 남은 일

- TLS: 로컬 전용이라 HTTP로 실행한다. 세션 쿠키는 `Secure`라 운영에서는 HTTPS가 전제다. ZAP의 HTTP Only Site 경보는 이 이유로 위험도를 정보로 낮춰 남긴다.
- 키 보관: 키는 환경 변수로 주입한다. 운영이라면 KMS·HSM과 봉투 암호화를 쓴다([trade-off](trade-offs/2026-12-21-key-rotation.md)).
- 속도 제한의 한계(core 한 대 전제, 같은 공인 IP 사용자): [trade-off](trade-offs/2026-12-10-rate-limit.md).
- 앱 서버와 DB를 모두 장악한 공격자는 감사 로그 키와 DB 밖 기록까지 바꿀 수 있다([감사 로그](domain/audit/README.md)).

-- 통정매매와 비정상 로그인 규칙. 통정매매는 상대 계좌를, 로그인 공격은 계좌 없이 IP를 남길 수 있다.

ALTER TABLE fds_alert DROP CONSTRAINT fds_alert_rule_check;
ALTER TABLE fds_alert ADD CONSTRAINT fds_alert_rule_check CHECK (rule IN ('SPOOFING', 'MATCHED_TRADE', 'LOGIN_ATTACK'));
ALTER TABLE fds_alert ALTER COLUMN account_id DROP NOT NULL;
ALTER TABLE fds_alert ADD COLUMN counterparty_id BIGINT REFERENCES account;
ALTER TABLE fds_alert ADD COLUMN ip VARCHAR(45);
ALTER TABLE fds_alert ADD CONSTRAINT fds_alert_target_check CHECK (account_id IS NOT NULL OR ip IS NOT NULL);

-- 탐지 작업자가 최근 체결과 최근 로그인 기록을 읽는다.
CREATE INDEX idx_execution_executed ON execution (executed_at);
CREATE INDEX idx_audit_login ON audit_log (created_at) WHERE action = 'LOGIN';

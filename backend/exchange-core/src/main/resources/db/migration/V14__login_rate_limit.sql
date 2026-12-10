-- IP별 로그인 실패 제한. 로그인을 시도할 때마다 이 IP의 최근 실패를 센다.
CREATE INDEX idx_audit_login_failed_ip ON audit_log (ip, created_at)
    WHERE action = 'LOGIN' AND result = 'LOGIN_FAILED';

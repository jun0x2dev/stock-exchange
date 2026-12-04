-- API 키와 요청 서명. 비밀키는 저장하지 않고 서버 비밀값과 키 ID로 다시 계산한다(HMAC 검증에는 원래 값이 필요하다).

CREATE TABLE api_key (
    key_id     VARCHAR(40) PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    revoked_at TIMESTAMPTZ
);
CREATE INDEX idx_api_key_user ON api_key (user_id, created_at DESC);

-- 한 번 쓴 nonce. 허용 시간(±30초)이 지난 것은 지운다. 그 뒤에는 시각 검사가 재전송을 막는다.
CREATE TABLE api_nonce (
    key_id    VARCHAR(40) NOT NULL REFERENCES api_key,
    nonce     VARCHAR(64) NOT NULL,
    signed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (key_id, nonce)
);
CREATE INDEX idx_api_nonce_signed ON api_nonce (signed_at);

GRANT SELECT, INSERT ON api_key TO exchange_app;
GRANT UPDATE (revoked_at) ON api_key TO exchange_app;
GRANT SELECT, INSERT, DELETE ON api_nonce TO exchange_app;
GRANT SELECT ON api_key TO exchange_readonly;

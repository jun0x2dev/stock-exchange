-- 2단계 인증(TOTP). 비밀값은 다시 계산할 수 없어 저장하되, DB 밖의 키로 암호화한다(AES-256-GCM, 사용자 ID에 묶음).

CREATE TABLE totp_credential (
    user_id      BIGINT      PRIMARY KEY REFERENCES users,
    secret_enc   BYTEA       NOT NULL,
    key_version  INT         NOT NULL CHECK (key_version > 0),
    -- 처음 코드를 맞힐 때까지는 등록 중이다. 등록 중에는 새 비밀값으로 바꿀 수 있다.
    confirmed_at TIMESTAMPTZ,
    -- 마지막으로 받은 시간 구간(30초). 이보다 늦은 구간의 코드만 받아 같은 코드를 다시 쓰지 못하게 한다.
    last_step    BIGINT,
    failed_count INT         NOT NULL DEFAULT 0 CHECK (failed_count >= 0),
    locked_until TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

GRANT SELECT, INSERT ON totp_credential TO exchange_app;
GRANT UPDATE (secret_enc, key_version, confirmed_at, last_step, failed_count, locked_until, created_at)
    ON totp_credential TO exchange_app;
-- 조회용 역할은 비밀값을 볼 수 없다.
GRANT SELECT (user_id, key_version, confirmed_at, failed_count, locked_until, created_at) ON totp_credential
    TO exchange_readonly;

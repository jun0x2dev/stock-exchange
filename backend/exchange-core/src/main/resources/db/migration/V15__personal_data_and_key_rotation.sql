-- 개인정보 암호화와 키 교체.

-- 연락처(가상 데이터만 쓴다). DB 밖의 데이터 키로 AES-256-GCM 암호화하고, 어느 버전의 키인지 함께 둔다.
ALTER TABLE users
    ADD COLUMN phone_enc         BYTEA,
    ADD COLUMN phone_key_version INT CHECK (phone_key_version > 0),
    ADD CONSTRAINT users_phone_pair CHECK ((phone_enc IS NULL) = (phone_key_version IS NULL));
GRANT UPDATE (phone_enc, phone_key_version) ON users TO exchange_app;
-- 조회용 역할에는 주지 않는다(V6에서 user_id, login_id, role만 허용).

-- 키 교체 작업자가 옛 버전의 값을 찾는다.
CREATE INDEX idx_users_phone_key ON users (phone_key_version) WHERE phone_enc IS NOT NULL;
CREATE INDEX idx_totp_key ON totp_credential (key_version);

-- 감사 로그 체인의 칸마다 해시를 만든 키의 버전을 남긴다. 키를 바꿔도 옛 키로 이전 칸을 검증한다.
-- 지금까지의 칸은 모두 첫 번째 키(버전 1)로 만들었다.
ALTER TABLE audit_chain ADD COLUMN key_version INT NOT NULL DEFAULT 1 CHECK (key_version > 0);
ALTER TABLE audit_chain ALTER COLUMN key_version DROP DEFAULT;

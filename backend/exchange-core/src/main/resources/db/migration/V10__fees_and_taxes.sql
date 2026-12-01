-- 수수료와 거래세. 수수료는 주문할 때의 수수료율로, 세금은 체결일의 세율로 계산하고 원 미만은 버린다(프로젝트 정책).

-- 세율은 시장마다 다르다.
ALTER TABLE stock ADD COLUMN market VARCHAR(10) NOT NULL DEFAULT 'KOSPI' CHECK (market IN ('KOSPI', 'KOSDAQ'));
UPDATE stock SET market = 'KOSDAQ' WHERE symbol IN ('900040', '900050', '900060');

-- 매도할 때 내는 세율의 이력. 체결일(한국 시간)에 시행 중인 가장 최근 행을 쓴다. 세율이 바뀌면 행을 추가한다.
CREATE TABLE tax_rate (
    market           VARCHAR(10)  NOT NULL CHECK (market IN ('KOSPI', 'KOSDAQ')),
    effective_date   DATE         NOT NULL,
    transaction_rate NUMERIC(7,6) NOT NULL CHECK (transaction_rate >= 0 AND transaction_rate < 0.01),
    rural_rate       NUMERIC(7,6) NOT NULL CHECK (rural_rate >= 0 AND rural_rate < 0.01),
    source           VARCHAR(300) NOT NULL,
    PRIMARY KEY (market, effective_date)
);
-- 실제로는 결제일(T+2) 기준이라 2025-12-29 체결분부터 적용됐다. 이 프로젝트는 체결 즉시 결제하므로 체결일로 적용한다.
INSERT INTO tax_rate VALUES
    ('KOSPI', DATE '2025-12-29', 0.000500, 0.001500,
     '증권거래세 0.05% + 농어촌특별세 0.15%. KB증권 공지(2025-12-18)·언론 보도로 확인. 시행령(2025-12-30 공포) 원문 확인 필요'),
    ('KOSDAQ', DATE '2025-12-29', 0.002000, 0.000000,
     '증권거래세 0.20%, 농어촌특별세 없음. KB증권 공지(2025-12-18)·언론 보도로 확인. 시행령(2025-12-30 공포) 원문 확인 필요');

-- 주문할 때의 수수료율. 매수 예약금은 남은 수량의 대금과 그 수수료다.
ALTER TABLE orders ADD COLUMN fee_rate NUMERIC(7,6) NOT NULL DEFAULT 0 CHECK (fee_rate >= 0 AND fee_rate < 0.01);
ALTER TABLE orders DROP CONSTRAINT orders_check3;
ALTER TABLE orders ADD CONSTRAINT orders_reserved_check CHECK (reserved_amount = CASE
    WHEN side = 'BUY' AND status IN ('ACCEPTED', 'OPEN', 'PARTIALLY_FILLED')
    THEN price * (quantity - filled_quantity) + CAST(floor(price * (quantity - filled_quantity) * fee_rate) AS BIGINT)
    ELSE 0 END);

-- 체결마다 낸 수수료와 세금.
ALTER TABLE execution ADD COLUMN buy_fee BIGINT NOT NULL DEFAULT 0 CHECK (buy_fee >= 0);
ALTER TABLE execution ADD COLUMN sell_fee BIGINT NOT NULL DEFAULT 0 CHECK (sell_fee >= 0);
ALTER TABLE execution ADD COLUMN transaction_tax BIGINT NOT NULL DEFAULT 0 CHECK (transaction_tax >= 0);
ALTER TABLE execution ADD COLUMN rural_tax BIGINT NOT NULL DEFAULT 0 CHECK (rural_tax >= 0);

-- 수수료와 세금을 받는 상대 계정. EXTERNAL처럼 잔고 컬럼을 갱신하지 않고 원장 합계로 본다.
ALTER TABLE account DROP CONSTRAINT account_account_type_check;
ALTER TABLE account ADD CONSTRAINT account_account_type_check CHECK (account_type IN ('CUSTOMER', 'EXTERNAL', 'FEE', 'TAX'));
CREATE UNIQUE INDEX uq_account_fee_tax ON account (account_type) WHERE account_type IN ('FEE', 'TAX');
INSERT INTO account (account_type) VALUES ('FEE'), ('TAX');

ALTER TABLE cash_ledger DROP CONSTRAINT cash_ledger_type_check;
ALTER TABLE cash_ledger ADD CONSTRAINT cash_ledger_type_check
    CHECK (type IN ('DEPOSIT', 'RESERVE', 'RELEASE', 'BUY', 'SELL', 'REVERSAL', 'FEE', 'TAX'));

GRANT SELECT ON tax_rate TO exchange_app, exchange_readonly;

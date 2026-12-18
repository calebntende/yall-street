CREATE TABLE intraday_account_value_history (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    cash_balance NUMERIC(19, 4) NOT NULL,
    equity_value NUMERIC(19, 4) NOT NULL,
    total_account_value NUMERIC(19, 4) NOT NULL,
    recorded_at TIMESTAMP NOT NULL,
    CONSTRAINT uq_intraday_account_history_user_time UNIQUE (user_id, recorded_at)
);

CREATE INDEX idx_intraday_account_history_user_time
    ON intraday_account_value_history (user_id, recorded_at);

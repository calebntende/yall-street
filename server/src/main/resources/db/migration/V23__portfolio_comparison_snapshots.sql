CREATE TABLE portfolio_snapshots (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    order_id BIGINT NOT NULL UNIQUE REFERENCES order_history(id),
    cash_balance NUMERIC(19, 4) NOT NULL,
    equity_value NUMERIC(19, 4) NOT NULL,
    total_account_value NUMERIC(19, 4) NOT NULL,
    recorded_at TIMESTAMP NOT NULL
);

CREATE INDEX portfolio_snapshots_user_recorded_idx
    ON portfolio_snapshots (user_id, recorded_at DESC);

CREATE TABLE portfolio_snapshot_positions (
    id BIGSERIAL PRIMARY KEY,
    snapshot_id BIGINT NOT NULL REFERENCES portfolio_snapshots(id) ON DELETE CASCADE,
    symbol VARCHAR(16) NOT NULL,
    quantity NUMERIC(19, 4) NOT NULL,
    market_value NUMERIC(19, 4) NOT NULL,
    CONSTRAINT portfolio_snapshot_positions_snapshot_symbol_key UNIQUE (snapshot_id, symbol)
);

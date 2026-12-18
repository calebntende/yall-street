CREATE TABLE price_alerts (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    symbol VARCHAR(10) NOT NULL,
    direction VARCHAR(5) NOT NULL CHECK (direction IN ('ABOVE', 'BELOW')),
    target_price NUMERIC(19, 4) NOT NULL CHECK (target_price > 0),
    status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'TRIGGERED', 'CANCELLED')),
    created_at TIMESTAMP NOT NULL,
    triggered_at TIMESTAMP,
    triggered_price NUMERIC(19, 4)
);

CREATE INDEX ix_price_alerts_active ON price_alerts (symbol) WHERE status = 'ACTIVE';
CREATE INDEX ix_price_alerts_user ON price_alerts (user_id, created_at DESC);

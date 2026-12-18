-- Portfolio Intelligence: persisted insights and the latest analytics snapshot per user.
CREATE TABLE IF NOT EXISTS insights (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    rule_key VARCHAR(120) NOT NULL,
    category VARCHAR(40) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    source VARCHAR(30) NOT NULL,
    title VARCHAR(200) NOT NULL,
    message VARCHAR(1000) NOT NULL,
    recommendation VARCHAR(600),
    metric_value DOUBLE PRECISION,
    threshold_value DOUBLE PRECISION,
    evidence TEXT NOT NULL DEFAULT '{}',
    status VARCHAR(20) NOT NULL,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ,
    CONSTRAINT uq_insights_user_rule UNIQUE (user_id, rule_key),
    CONSTRAINT ck_insights_status CHECK (status IN ('ACTIVE', 'DISMISSED', 'RESOLVED', 'EXPIRED')),
    CONSTRAINT ck_insights_severity CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL'))
);

CREATE INDEX IF NOT EXISTS ix_insights_user_status ON insights (user_id, status, updated_at DESC);

-- One row per user; source_event_at stops an older event from overwriting a newer result.
CREATE TABLE IF NOT EXISTS portfolio_analytics_snapshots (
    user_id BIGINT PRIMARY KEY,
    payload TEXT NOT NULL,
    hhi DOUBLE PRECISION,
    source_event_at TIMESTAMPTZ NOT NULL,
    computed_at TIMESTAMPTZ NOT NULL
);

-- Transactional outbox: rows are written in the same transaction as the business change and relayed to Kafka.
CREATE TABLE outbox_events (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    topic VARCHAR(120) NOT NULL,
    message_key VARCHAR(120) NOT NULL,
    event_type VARCHAR(60) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error VARCHAR(500)
);

CREATE INDEX ix_outbox_events_unsent ON outbox_events (id) WHERE sent_at IS NULL;

-- Consumer-side deduplication: one row per (consumer, event) handled.
CREATE TABLE processed_events (
    consumer VARCHAR(80) NOT NULL,
    event_id UUID NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

-- Append-only, replayable record of every order and alert event.
CREATE TABLE audit_log (
    event_id UUID PRIMARY KEY,
    topic VARCHAR(120) NOT NULL,
    message_key VARCHAR(120),
    event_type VARCHAR(60) NOT NULL,
    payload TEXT NOT NULL,
    occurred_at TIMESTAMPTZ,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    kafka_partition INTEGER,
    kafka_offset BIGINT
);

CREATE INDEX ix_audit_log_occurred ON audit_log (occurred_at);

CREATE FUNCTION audit_log_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_log_immutable
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_immutable();

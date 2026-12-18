-- Per-client daily execution counts, maintained by the same projection job as the instrument table
-- so analyst client statistics never scan trade_history on request.
CREATE TABLE analyst_daily_client_activity (
    activity_date DATE NOT NULL,
    user_id BIGINT NOT NULL,
    execution_count BIGINT NOT NULL CHECK (execution_count > 0),
    buy_count BIGINT NOT NULL DEFAULT 0 CHECK (buy_count >= 0),
    sell_count BIGINT NOT NULL DEFAULT 0 CHECK (sell_count >= 0),
    PRIMARY KEY (activity_date, user_id)
);

-- Rebuild both projections together from the first trade so they stay consistent.
DELETE FROM analyst_daily_instrument_activity;

UPDATE analyst_projection_checkpoint
SET last_trade_id = 0, updated_at = CURRENT_TIMESTAMP
WHERE projection_name = 'instrument-activity';

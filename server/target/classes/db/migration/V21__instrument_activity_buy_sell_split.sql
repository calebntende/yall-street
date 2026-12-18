-- Track buy and sell executions separately; execution_count stays the total.
ALTER TABLE analyst_daily_instrument_activity
    ADD COLUMN buy_count BIGINT NOT NULL DEFAULT 0 CHECK (buy_count >= 0),
    ADD COLUMN sell_count BIGINT NOT NULL DEFAULT 0 CHECK (sell_count >= 0);

-- Existing rows have no side information; rebuild the projection from the first trade.
DELETE FROM analyst_daily_instrument_activity;

UPDATE analyst_projection_checkpoint
SET last_trade_id = 0, updated_at = CURRENT_TIMESTAMP
WHERE projection_name = 'instrument-activity';

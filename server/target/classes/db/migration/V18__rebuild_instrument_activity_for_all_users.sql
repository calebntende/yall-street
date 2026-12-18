-- The projection initially counted only CLIENT users; rebuild it from the start so every account is included.
DELETE FROM analyst_daily_instrument_activity;

UPDATE analyst_projection_checkpoint
SET last_trade_id = 0, updated_at = CURRENT_TIMESTAMP
WHERE projection_name = 'instrument-activity';

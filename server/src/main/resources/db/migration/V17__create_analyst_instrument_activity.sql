CREATE TABLE analyst_projection_checkpoint (
    projection_name VARCHAR(50) PRIMARY KEY,
    last_trade_id BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO analyst_projection_checkpoint (projection_name, last_trade_id)
VALUES ('instrument-activity', 0);

CREATE TABLE analyst_daily_instrument_activity (
    activity_date DATE NOT NULL,
    symbol VARCHAR(10) NOT NULL,
    execution_count BIGINT NOT NULL CHECK (execution_count > 0),
    PRIMARY KEY (activity_date, symbol)
);

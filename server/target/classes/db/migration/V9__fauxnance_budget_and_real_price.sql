-- Persisted per-day (America/New_York) count of Fauxnance API calls made by this app.
CREATE TABLE fauxnance_api_usage (
    usage_date DATE PRIMARY KEY,
    calls INTEGER NOT NULL DEFAULT 0
);

-- Last price that came from Fauxnance itself (null until the first real quote); current_price may be a smoothed tick.
ALTER TABLE market_quotes
    ADD COLUMN real_price DECIMAL(19, 4);

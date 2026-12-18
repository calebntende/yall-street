ALTER TABLE companies ADD COLUMN asset_type VARCHAR(30);

UPDATE companies SET asset_type = 'ETF' WHERE symbol IN ('SPY', 'QQQ', 'VTI');
UPDATE companies SET asset_type = 'Equity' WHERE asset_type IS NULL AND symbol IN ('AAPL', 'MSFT', 'NVDA', 'GOOGL', 'AMZN', 'TSLA');

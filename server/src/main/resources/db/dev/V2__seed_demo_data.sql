INSERT INTO users (username, email, password_hash, role) VALUES
    ('alice', 'alice@example.com', '$2b$10$yb22AnT/f89iNMJYOspQI.Zozylb1IPOklHoUk8FqAgMRiUCUF7Wy', 'CLIENT'),
    ('bob', 'bob@example.com', '$2b$10$yb22AnT/f89iNMJYOspQI.Zozylb1IPOklHoUk8FqAgMRiUCUF7Wy', 'TRADING_OPS'),
    ('priya', 'priya@example.com', '$2b$10$yb22AnT/f89iNMJYOspQI.Zozylb1IPOklHoUk8FqAgMRiUCUF7Wy', 'ANALYST');

INSERT INTO portfolio_positions (user_id, symbol, quantity, average_price)
SELECT id, 'VTI', 100.0000, 270.0000 FROM users WHERE username = 'alice';
INSERT INTO portfolio_positions (user_id, symbol, quantity, average_price)
SELECT id, 'AAPL', 75.0000, 215.0000 FROM users WHERE username = 'alice';
INSERT INTO portfolio_positions (user_id, symbol, quantity, average_price)
SELECT id, 'MSFT', 30.0000, 395.0000 FROM users WHERE username = 'alice';
INSERT INTO portfolio_positions (user_id, symbol, quantity, average_price)
SELECT id, 'NVDA', 150.0000, 110.0000 FROM users WHERE username = 'alice';
INSERT INTO portfolio_positions (user_id, symbol, quantity, average_price)
SELECT id, 'GOOGL', 8.0000, 170.0000 FROM users WHERE username = 'bob';

INSERT INTO watchlist_symbols (user_id, symbol)
SELECT id, 'SPY' FROM users WHERE username = 'alice';
INSERT INTO watchlist_symbols (user_id, symbol)
SELECT id, 'QQQ' FROM users WHERE username = 'alice';
INSERT INTO watchlist_symbols (user_id, symbol)
SELECT id, 'TSLA' FROM users WHERE username = 'alice';
INSERT INTO watchlist_symbols (user_id, symbol)
SELECT id, 'AMZN' FROM users WHERE username = 'alice';
INSERT INTO watchlist_symbols (user_id, symbol)
SELECT id, 'GOOGL' FROM users WHERE username = 'bob';

INSERT INTO accounts (user_id, cash_balance)
SELECT id, 20000.0000 FROM users WHERE username = 'alice';
INSERT INTO accounts (user_id, cash_balance)
SELECT id, 18640.0000 FROM users WHERE username = 'bob';

INSERT INTO market_quotes (symbol, current_price, daily_change_percent, price_as_of, source) VALUES
    ('VTI', 287.4500, 0.6200, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('AAPL', 237.6400, -0.3500, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('MSFT', 421.3000, 0.8800, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('NVDA', 138.6200, 1.9400, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('GOOGL', 180.0000, -0.5000, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('SPY', 585.2000, 0.4100, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('QQQ', 512.7500, 0.7700, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('TSLA', 342.1800, -1.6200, TIMESTAMP '2026-11-11 16:00:00', 'DEMO'),
    ('AMZN', 212.4000, 0.2900, TIMESTAMP '2026-11-11 16:00:00', 'DEMO');

INSERT INTO trade_history (user_id, side, symbol, quantity, unit_price, total_value, executed_at)
SELECT id, 'BUY', 'VTI', 100.0000, 270.0000, 27000.0000, TIMESTAMP '2026-10-20 10:00:00'
FROM users WHERE username = 'alice';
INSERT INTO trade_history (user_id, side, symbol, quantity, unit_price, total_value, executed_at)
SELECT id, 'BUY', 'AAPL', 75.0000, 215.0000, 16125.0000, TIMESTAMP '2026-10-27 10:00:00'
FROM users WHERE username = 'alice';
INSERT INTO trade_history (user_id, side, symbol, quantity, unit_price, total_value, executed_at)
SELECT id, 'BUY', 'MSFT', 30.0000, 395.0000, 11850.0000, TIMESTAMP '2026-11-04 10:00:00'
FROM users WHERE username = 'alice';
INSERT INTO trade_history (user_id, side, symbol, quantity, unit_price, total_value, executed_at)
SELECT id, 'BUY', 'NVDA', 150.0000, 110.0000, 16500.0000, TIMESTAMP '2026-11-10 10:00:00'
FROM users WHERE username = 'alice';
INSERT INTO trade_history (user_id, side, symbol, quantity, unit_price, total_value, executed_at)
SELECT id, 'BUY', 'GOOGL', 8.0000, 170.0000, 1360.0000, TIMESTAMP '2026-11-03 10:00:00'
FROM users WHERE username = 'bob';

INSERT INTO account_value_history (user_id, cash_balance, equity_value, total_account_value, recorded_at)
SELECT u.id, 20000.00, t.total_value - 20000.00, t.total_value,
       TIMESTAMP '2026-11-11 16:00:00' - t.day_offset * INTERVAL '1 day'
FROM users u
CROSS JOIN (
    SELECT day_offset,
           ROUND((100000 - 128.0667 * day_offset + 400 * SIN(day_offset * PI() / 15))::numeric, 2) AS total_value
    FROM generate_series(0, 89) AS days(day_offset)
) t
WHERE u.username = 'alice';
INSERT INTO account_value_history (user_id, cash_balance, equity_value, total_account_value, recorded_at)
SELECT id, 18640.0000, 1360.0000, 20000.0000, TIMESTAMP '2026-11-10 16:00:00'
FROM users WHERE username = 'bob';

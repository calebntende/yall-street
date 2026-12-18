ALTER TABLE order_history
    ADD COLUMN order_type VARCHAR(10) NOT NULL DEFAULT 'MARKET',
    ADD COLUMN limit_price DECIMAL(19, 4);

ALTER TABLE order_history
    ADD CONSTRAINT ck_order_history_order_type CHECK (
        (order_type = 'MARKET' AND limit_price IS NULL)
        OR (order_type = 'LIMIT' AND limit_price > 0)
    );

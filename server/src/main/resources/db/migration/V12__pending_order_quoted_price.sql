-- Price seen when a closed-market order was placed; it is the price the order fills at on reopen.
ALTER TABLE order_history
    ADD COLUMN quoted_price DECIMAL(19, 4) CHECK (quoted_price >= 0);

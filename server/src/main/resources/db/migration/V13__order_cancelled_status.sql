ALTER TABLE order_history
    DROP CONSTRAINT order_history_status_check;

ALTER TABLE order_history
    ADD CONSTRAINT order_history_status_check CHECK (status IN ('EXECUTED', 'REJECTED', 'PENDING', 'CANCELLED'));

ALTER TABLE order_history
    DROP CONSTRAINT ck_order_history_outcome;

ALTER TABLE order_history
    ADD CONSTRAINT ck_order_history_outcome CHECK (
        (status = 'EXECUTED' AND unit_price IS NOT NULL AND total_value IS NOT NULL
            AND executed_at IS NOT NULL AND rejection_code IS NULL AND rejection_reason IS NULL)
        OR
        (status = 'REJECTED' AND executed_at IS NULL
            AND rejection_code IS NOT NULL AND rejection_reason IS NOT NULL)
        OR
        (status IN ('PENDING', 'CANCELLED') AND unit_price IS NULL AND total_value IS NULL
            AND executed_at IS NULL AND rejection_code IS NULL AND rejection_reason IS NULL)
    );

COMMENT ON COLUMN order_history.quoted_price IS
    'Price seen at placement; sizes the cash held by a scheduled order. Orders fill at the price when they execute.';

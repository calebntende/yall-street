ALTER TABLE order_history
    DROP CONSTRAINT order_history_status_check;

ALTER TABLE order_history
    ADD CONSTRAINT order_history_status_check CHECK (status IN ('EXECUTED', 'REJECTED', 'PENDING'));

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
        (status = 'PENDING' AND unit_price IS NULL AND total_value IS NULL
            AND executed_at IS NULL AND rejection_code IS NULL AND rejection_reason IS NULL)
    );

CREATE INDEX ix_order_history_pending
    ON order_history(submitted_at, id)
    WHERE status = 'PENDING';
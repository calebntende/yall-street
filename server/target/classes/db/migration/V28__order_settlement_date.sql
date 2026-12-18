ALTER TABLE order_history ADD COLUMN settled_at TIMESTAMP;

-- Crypto settles when it executes; everything else settles at 09:30 on the next business day.
UPDATE order_history o
SET settled_at = CASE
    WHEN LOWER(COALESCE((SELECT c.asset_type FROM companies c WHERE c.symbol = o.symbol), '')) = 'crypto'
        THEN o.executed_at
    ELSE (o.executed_at::date + CASE EXTRACT(DOW FROM o.executed_at)
        WHEN 5 THEN 3
        WHEN 6 THEN 2
        ELSE 1
    END) + TIME '09:30'
END
WHERE o.status = 'EXECUTED' AND o.executed_at IS NOT NULL;

COMMENT ON COLUMN order_history.settled_at IS
    'Moment an executed order settles; it counts as settled once the market clock reaches it.';

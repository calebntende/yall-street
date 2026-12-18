ALTER TABLE order_history ADD COLUMN status_changed_at TIMESTAMP;

-- Moment an order was rejected or cancelled. Older rows only know the submission time.
UPDATE order_history SET status_changed_at = submitted_at WHERE status IN ('REJECTED', 'CANCELLED');

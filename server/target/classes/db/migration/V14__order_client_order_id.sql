-- Durable idempotency key for order placement (REST Idempotency-Key header and STOMP clientOrderId).
-- Only EXECUTED and PENDING orders keep the key, so a rejected order can be retried with the same id.
ALTER TABLE order_history
    ADD COLUMN client_order_id VARCHAR(64);

CREATE UNIQUE INDEX uq_order_history_client_order
    ON order_history (user_id, client_order_id)
    WHERE client_order_id IS NOT NULL;

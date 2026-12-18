package com.neueda.leap.ws;

import com.neueda.leap.service.OrderService.OrderExecutedEvent;
import com.neueda.leap.service.OrderService.OrderResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Pushes committed order and position changes to the owning user, whichever channel placed the order. Used only while Kafka is off. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "false", matchIfMissing = true)
public class OrderEventPublisher {

    public record OrderUpdate(String clientOrderId, String orderId, String status, String side, String symbol,
            BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime executedAt,
            String orderType, BigDecimal limitPrice) {
        public OrderUpdate(String clientOrderId, String orderId, String status, String side, String symbol,
                BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime executedAt) {
            this(clientOrderId, orderId, status, side, symbol, quantity, unitPrice, totalAmount, executedAt,
                    "MARKET", null);
        }
    }

    public record PositionUpdate(String symbol, String side, String ts) {}

    private final SimpMessagingTemplate messaging;

    public OrderEventPublisher(SimpMessagingTemplate messaging) {
        this.messaging = messaging;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onExecuted(OrderExecutedEvent event) {
        OrderResult r = event.result();
        messaging.convertAndSendToUser(event.username(), "/queue/orders", new OrderUpdate(
                event.clientOrderId(), String.valueOf(r.orderId()), r.status(), r.side(), r.symbol(),
                r.quantity(), r.unitPrice(), r.totalAmount(), r.executedAt(), r.orderType(), r.limitPrice()));
        if ("PENDING".equals(r.status())) return;
        messaging.convertAndSendToUser(event.username(), "/queue/positions",
                new PositionUpdate(r.symbol(), r.side(), Instant.now().toString()));
    }
}

package com.neueda.leap.ws;

import com.neueda.leap.kafka.TradeNotificationConsumer.NotificationCreated;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class TradeNotificationPublisher {

    private final SimpMessagingTemplate messaging;

    public TradeNotificationPublisher(SimpMessagingTemplate messaging) {
        this.messaging = messaging;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void publish(NotificationCreated event) {
        messaging.convertAndSendToUser(event.username(), "/queue/notifications", event.notification());
    }
}

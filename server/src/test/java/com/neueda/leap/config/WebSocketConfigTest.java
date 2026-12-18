package com.neueda.leap.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

class WebSocketConfigTest {

    @Test
    void nestedTopicDestinationUsesRabbitCompatibleRoutingKey() {
        Message<?> message = message("/topic/admin/metrics");

        Message<?> relayed = WebSocketConfig.toRabbitTopicDestination(message);

        assertEquals("/topic/admin.metrics", StompHeaderAccessor.wrap(relayed).getDestination());
    }

    @Test
    void nonNestedDestinationsAreUnchanged() {
        Message<?> topic = message("/topic/prices.AAPL");
        Message<?> queue = message("/queue/orders");

        assertSame(topic, WebSocketConfig.toRabbitTopicDestination(topic));
        assertSame(queue, WebSocketConfig.toRabbitTopicDestination(queue));
    }

    private static Message<?> message(String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination(destination);
        return MessageBuilder.createMessage("payload", accessor.getMessageHeaders());
    }
}

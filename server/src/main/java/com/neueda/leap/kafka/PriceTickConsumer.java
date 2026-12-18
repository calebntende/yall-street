package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.ws.PriceStreamer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Every server instance needs every tick for its own WebSocket clients, so each instance uses its own consumer group
 * and starts from the latest offset instead of replaying old ticks.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class PriceTickConsumer {

    private final ObjectMapper mapper;
    private final PriceStreamer streamer;

    public PriceTickConsumer(ObjectMapper mapper, PriceStreamer streamer) {
        this.mapper = mapper;
        this.streamer = streamer;
    }

    @KafkaListener(topics = Topics.PRICES_TICKS,
            groupId = "#{'leap-prices-' + T(java.util.UUID).randomUUID()}",
            properties = {"auto.offset.reset=latest"})
    public void onTick(ConsumerRecord<String, String> record) throws JsonProcessingException {
        PriceTickEvent tick = mapper.readValue(record.value(), PriceTickEvent.class);
        streamer.publish(tick.symbol(), tick.price());
    }
}

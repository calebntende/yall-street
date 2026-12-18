package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/** Topics, retry and dead-letter handling. Only active when app.kafka.enabled=true. */
@Configuration
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class KafkaConfig {

    private static final String THIRTY_DAYS_MS = "2592000000";
    private static final String ONE_HOUR_MS = "3600000";

    @Bean
    KafkaAdmin.NewTopics leapTopics(@Value("${app.kafka.partitions:6}") int partitions,
            @Value("${app.kafka.replicas:1}") short replicas) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(Topics.ORDERS_PLACED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                TopicBuilder.name(Topics.ORDERS_FILLED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                TopicBuilder.name(Topics.ORDERS_REJECTED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                TopicBuilder.name(Topics.ORDERS_CANCELLED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                TopicBuilder.name(Topics.TRADES_EXECUTED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                TopicBuilder.name(Topics.ALERTS_TRIGGERED).partitions(partitions).replicas(replicas)
                        .config("retention.ms", THIRTY_DAYS_MS).build(),
                // Ticks are only useful live, so keep an hour.
                TopicBuilder.name(Topics.PRICES_TICKS).partitions(partitions).replicas(replicas)
                        .config("retention.ms", ONE_HOUR_MS).build(),
                dlt(Topics.ORDERS_PLACED, replicas), dlt(Topics.ORDERS_FILLED, replicas),
                dlt(Topics.ORDERS_REJECTED, replicas), dlt(Topics.ORDERS_CANCELLED, replicas),
                dlt(Topics.TRADES_EXECUTED, replicas), dlt(Topics.ALERTS_TRIGGERED, replicas),
                dlt(Topics.PRICES_TICKS, replicas));
    }

    private static org.apache.kafka.clients.admin.NewTopic dlt(String topic, short replicas) {
        return TopicBuilder.name(topic + Topics.DLT_SUFFIX).partitions(1).replicas(replicas)
                .config("retention.ms", THIRTY_DAYS_MS).build();
    }

    /** Retries with backoff, then publishes the record to <topic>.dlt and moves on; poison messages never block a partition. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, MeterRegistry registry) {
        Counter published = Counter.builder("leap.kafka.dlt.published").description("Records sent to a dead-letter topic")
                .register(registry);
        // Partition -1 lets Kafka choose, so the single-partition DLT works for every source partition.
        DeadLetterPublishingRecoverer dlt = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + Topics.DLT_SUFFIX, -1));
        ConsumerRecordRecoverer counted = (record, ex) -> {
            published.increment();
            dlt.accept(record, ex);
        };
        ExponentialBackOff backOff = new ExponentialBackOff(500, 2);
        backOff.setMaxElapsedTime(7_500);
        DefaultErrorHandler handler = new DefaultErrorHandler(counted, backOff);
        handler.addNotRetryableExceptions(JsonProcessingException.class, IllegalArgumentException.class);
        return handler;
    }
}

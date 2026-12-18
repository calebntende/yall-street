package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.controller.HomeController;
import com.neueda.leap.controller.PortfolioController.PositionResponse;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Publishes a fresh, account-specific view of committed state after each trade. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class ClientPortfolioConsumer {

    public record PortfolioSnapshot(
            java.util.UUID eventId,
            Long accountId,
            Instant generatedAt,
            HomeController.HomeResponse account,
            List<PositionResponse> positions) {}

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final UserRepository users;
    private final PortfolioPositionRepository positions;
    private final HomeController home;
    private final SimpMessagingTemplate messaging;

    public ClientPortfolioConsumer(
            ObjectMapper mapper,
            ProcessedEvents processed,
            UserRepository users,
            PortfolioPositionRepository positions,
            HomeController home,
            SimpMessagingTemplate messaging) {
        this.mapper = mapper;
        this.processed = processed;
        this.users = users;
        this.positions = positions;
        this.home = home;
        this.messaging = messaging;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_PORTFOLIO)
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        Objects.requireNonNull(event.eventId(), "Trade event eventId is required");
        Long accountId = Objects.requireNonNull(event.accountId(), "Trade event accountId is required");
        if (!processed.firstTime(Topics.GROUP_PORTFOLIO, event.eventId().toString())) return;

        User user = users.findById(accountId)
                .orElseThrow(() -> new IllegalStateException("Trade event references unknown account " + accountId));
        HomeController.HomeResponse account = home.homeFor(user, false);
        List<PositionResponse> holdings = positions.findAllByUserId(accountId).stream()
                .map(position -> new PositionResponse(
                        position.getSymbol(), position.getQuantity(), position.getAveragePrice()))
                .toList();
        messaging.convertAndSendToUser(user.getUsername(), "/queue/portfolio",
                new PortfolioSnapshot(event.eventId(), accountId, Instant.now(), account, holdings));
    }
}

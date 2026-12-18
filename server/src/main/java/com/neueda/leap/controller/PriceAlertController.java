package com.neueda.leap.controller;

import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PriceAlert;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PriceAlertRepository;
import com.neueda.leap.repository.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Price alerts are evaluated from the prices.ticks topic, so these endpoints exist only when Kafka is enabled. */
@RestController
@RequestMapping("/yall/alerts")
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class PriceAlertController {

    static final int MAX_ACTIVE_PER_USER = 20;

    public record CreateAlert(
            @NotNull @Pattern(regexp = "[A-Za-z.\\-]{1,10}") String symbol,
            @NotNull @Pattern(regexp = "ABOVE|BELOW") String direction,
            @NotNull @DecimalMin(value = "0.0001") BigDecimal targetPrice) {}

    public record AlertResponse(Long id, String symbol, String direction, BigDecimal targetPrice, String status,
            LocalDateTime createdAt, LocalDateTime triggeredAt, BigDecimal triggeredPrice) {}

    private final PriceAlertRepository alerts;
    private final UserRepository users;
    private final MarketQuoteRepository quotes;

    public PriceAlertController(PriceAlertRepository alerts, UserRepository users, MarketQuoteRepository quotes) {
        this.alerts = alerts;
        this.users = users;
        this.quotes = quotes;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public AlertResponse create(@Valid @RequestBody CreateAlert request, Authentication authentication) {
        User user = user(authentication);
        String symbol = request.symbol().toUpperCase(Locale.ROOT);
        MarketQuote quote = quotes.findById(symbol).orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND, "No market quote is available for " + symbol + "."));
        // Alerts fire on price changes, so a target that is already met would wait for the next move.
        boolean alreadyMet = "ABOVE".equals(request.direction())
                ? quote.getCurrentPrice().compareTo(request.targetPrice()) >= 0
                : quote.getCurrentPrice().compareTo(request.targetPrice()) <= 0;
        if (alreadyMet) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The target price has already been reached; choose a price the market has not yet crossed.");
        }
        if (alerts.countByUserIdAndStatus(user.getId(), "ACTIVE") >= MAX_ACTIVE_PER_USER) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You can have at most " + MAX_ACTIVE_PER_USER + " active alerts.");
        }
        return toResponse(alerts.save(new PriceAlert(user.getId(), symbol, request.direction(),
                request.targetPrice(), LocalDateTime.now())));
    }

    @GetMapping
    public List<AlertResponse> list(Authentication authentication) {
        return alerts.findTop100ByUserIdOrderByCreatedAtDesc(user(authentication).getId()).stream()
                .map(PriceAlertController::toResponse).toList();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void cancel(@PathVariable Long id, Authentication authentication) {
        if (alerts.cancel(id, user(authentication).getId()) != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active alert not found.");
        }
    }

    private User user(Authentication authentication) {
        return users.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
    }

    private static AlertResponse toResponse(PriceAlert a) {
        return new AlertResponse(a.getId(), a.getSymbol(), a.getDirection(), a.getTargetPrice(), a.getStatus(),
                a.getCreatedAt(), a.getTriggeredAt(), a.getTriggeredPrice());
    }
}

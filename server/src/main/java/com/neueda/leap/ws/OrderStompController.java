package com.neueda.leap.ws;

import com.neueda.leap.service.OrderService;
import com.neueda.leap.service.OrderService.OrderResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

/** Trading commands over STOMP. Results arrive on /user/queue/orders (from OrderEventPublisher) and failures on /user/queue/errors. */
@Controller
public class OrderStompController {

    public record PlaceOrder(
            @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9\\-_]+") String clientOrderId,
            @NotBlank @Pattern(regexp = "BUY|SELL") String side,
            @NotBlank @Pattern(regexp = "[A-Za-z.\\-]{1,10}") String symbol,
            @Positive @Max(1_000_000) int quantity,
            @Pattern(regexp = "MARKET|LIMIT") String orderType,
            @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal limitPrice) {
        public PlaceOrder(String clientOrderId, String side, String symbol, int quantity) {
            this(clientOrderId, side, symbol, quantity, "MARKET", null);
        }
    }

    public record StompError(String code, String message, String clientOrderId) {}

    static final int MAX_COMMANDS = 10;
    static final long WINDOW_MS = 10_000;

    private final OrderService orders;
    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();

    public OrderStompController(OrderService orders, SimpMessagingTemplate messaging, Clock clock) {
        this.orders = orders;
        this.messaging = messaging;
        this.clock = clock;
    }

    @MessageMapping("orders.place")
    public void place(@Valid @Payload PlaceOrder command, Principal principal) {
        String user = principal.getName();
        checkRate(user);
        // Idempotency is durable: a repeated clientOrderId makes the service return the stored outcome without trading.
        OrderResult result = command.orderType() == null || "MARKET".equals(command.orderType())
                ? orders.placeOrder(command.side(), user, command.symbol(), command.quantity(), command.clientOrderId())
                : orders.placeOrder(command.side(), user, command.symbol(), command.quantity(),
                        command.orderType(), command.limitPrice(), command.clientOrderId());
        if (result.replayed()) {
            resend(user, command.clientOrderId(), result);
        } else if (!"EXECUTED".equals(result.status()) && !"PENDING".equals(result.status())) {
            sendError(user, new StompError(result.code(), result.message(), command.clientOrderId()));
        }
    }

    @MessageMapping("orders.cancel")
    public void cancel(Principal principal) {
        sendError(principal.getName(), new StompError("NOT_SUPPORTED", "Cancel pending orders through order history.", null));
    }

    @MessageMapping("orders.amend")
    public void amend(Principal principal) {
        sendError(principal.getName(), new StompError("NOT_SUPPORTED",
                "Order amendments are not supported. Cancel a pending order and place a new one.", null));
    }

    @MessageMapping({"prices.subscribe", "prices.unsubscribe"})
    public void prices() {
        // Prices are published for every tracked symbol; the subscription itself is the client's interest signal.
    }

    @MessageExceptionHandler
    @SendToUser(destinations = "/queue/errors", broadcast = false)
    public StompError handle(Exception e) {
        if (e instanceof RateLimited) return new StompError("RATE_LIMITED", "Too many commands; slow down.", null);
        if (e instanceof org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException
                || e instanceof jakarta.validation.ConstraintViolationException) {
            return new StompError("INVALID_COMMAND", "The order command was not valid.", null);
        }
        // Internal details and payloads are deliberately not echoed or logged.
        return new StompError("INTERNAL_ERROR", "The command could not be processed.", null);
    }

    static final class RateLimited extends RuntimeException {
        RateLimited() { super("rate limited", null, false, false); }
    }

    private void checkRate(String user) {
        long now = clock.millis();
        Deque<Long> times = recent.computeIfAbsent(user, key -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > WINDOW_MS) times.pollFirst();
            if (times.size() >= MAX_COMMANDS) throw new RateLimited();
            times.addLast(now);
        }
    }

    private void resend(String user, String clientOrderId, OrderResult r) {
        messaging.convertAndSendToUser(user, "/queue/orders", new OrderEventPublisher.OrderUpdate(
                clientOrderId, String.valueOf(r.orderId()), r.status(), r.side(), r.symbol(),
                r.quantity(), r.unitPrice(), r.totalAmount(), r.executedAt(), r.orderType(), r.limitPrice()));
    }

    private void sendError(String user, StompError error) {
        messaging.convertAndSendToUser(user, "/queue/errors", error);
    }
}

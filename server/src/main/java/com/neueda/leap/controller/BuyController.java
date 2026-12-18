package com.neueda.leap.controller;

import com.neueda.leap.service.OrderService;
import com.neueda.leap.exception.ApiErrorResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class BuyController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final Pattern IDEMPOTENCY_KEY_FORMAT = Pattern.compile("[A-Za-z0-9\\-_]{1,64}");

    private final OrderService orderService;

    public BuyController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping({"/api/orders/buy", "/yall/orders/buy"})
    public ResponseEntity<?> placeBuyOrder(@Valid @RequestBody OrderRequest request, Authentication authentication,
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        return placeOrder("BUY", request, authentication, idempotencyKey);
    }

    @PostMapping({"/api/orders/sell", "/yall/orders/sell"})
    public ResponseEntity<?> placeSellOrder(@Valid @RequestBody OrderRequest request, Authentication authentication,
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        return placeOrder("SELL", request, authentication, idempotencyKey);
    }

    @GetMapping({"/api/orders", "/yall/orders"})
    public List<OrderService.OrderRecord> getOrderHistory(Authentication authentication) {
        return orderService.getOrderHistory(authentication.getName());
    }

    /** Looks up an order by its client-generated id so a client that lost the response can learn the real outcome. */
    @GetMapping({"/api/orders/client/{clientOrderId}", "/yall/orders/client/{clientOrderId}"})
    public ResponseEntity<?> getOrderByClientId(@PathVariable String clientOrderId, Authentication authentication) {
        if (!IDEMPOTENCY_KEY_FORMAT.matcher(clientOrderId).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client order id.");
        }
        OrderService.OrderResult result = orderService.findByClientOrderId(authentication.getName(), clientOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No order was recorded for this id."));
        return ResponseEntity.ok(new OrderResponse(
                result.orderId().toString(), result.side(), result.status(), result.symbol(),
                result.quantity(), result.unitPrice(), result.totalAmount(), result.submittedAt(),
                result.executedAt(), result.message(), result.orderType(), result.limitPrice()));
    }

    private ResponseEntity<?> placeOrder(String side, OrderRequest request, Authentication authentication,
            String idempotencyKey) {
        if (idempotencyKey != null && !IDEMPOTENCY_KEY_FORMAT.matcher(idempotencyKey).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key must be 1-64 letters, digits, hyphens or underscores.");
        }
        OrderService.OrderResult result = orderService.placeOrder(
                side, authentication.getName(), request.symbol(), request.quantity(),
                request.orderType() == null ? "MARKET" : request.orderType(),
                request.limitPrice(), idempotencyKey);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(result.httpStatus());
        if (result.replayed()) response.header("Idempotent-Replayed", "true");
        if ("EXECUTED".equals(result.status()) || "PENDING".equals(result.status())) {
            return response.body(new OrderResponse(
                    result.orderId().toString(), result.side(), result.status(), result.symbol(),
                result.quantity(), result.unitPrice(), result.totalAmount(), result.submittedAt(),
                result.executedAt(), result.message(), result.orderType(), result.limitPrice()));
        }
        return response.body(new ApiErrorResponse(
                result.code(), result.message(), null, result.orderId().toString(), result.status()));
    }

    public record OrderRequest(@NotBlank String symbol, @Positive int quantity,
            String orderType, @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal limitPrice) {}

    public record OrderResponse(String orderId, String side, String status, String symbol,
            BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime submittedAt,
            LocalDateTime executedAt, String message, String orderType, BigDecimal limitPrice) {}

}

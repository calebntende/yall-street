package com.neueda.leap.controller;

import com.neueda.leap.service.OrderService;
import com.neueda.leap.exception.ApiErrorResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/yall/orders")
public class OrderHistoryController {

    private static final int MAX_PAGE_SIZE = 100;
    private final OrderService orderService;

    public OrderHistoryController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping("/history")
    public ResponseEntity<?> history(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String side,
            @RequestParam(required = false) String instrumentType) {
        if (page < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            return ResponseEntity.badRequest().body(ApiErrorResponse.of(
                "INVALID_PAGINATION", "Page must be non-negative and pageSize must be between 1 and 100."));
        }
        String storedStatus = storedStatus(status);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status) && storedStatus == null) {
            return ResponseEntity.badRequest().body(ApiErrorResponse.of(
                "INVALID_STATUS", "Status must be ALL, PENDING, EXECUTED, REJECTED, or CANCELLED."));
        }
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            return ResponseEntity.badRequest().body(ApiErrorResponse.of(
                "INVALID_DATE_RANGE", "Start date must not be after end date."));
        }
        if (side != null && !side.isBlank() && !"ALL".equalsIgnoreCase(side)
                && !"BUY".equalsIgnoreCase(side) && !"SELL".equalsIgnoreCase(side)) {
            return ResponseEntity.badRequest().body(ApiErrorResponse.of(
                "INVALID_SIDE", "Side must be ALL, BUY, or SELL."));
        }
        LocalDateTime from = startDate == null ? null : startDate.atStartOfDay();
        LocalDateTime until = endDate == null ? null : endDate.plusDays(1).atStartOfDay();
        return ResponseEntity.ok(orderService.getOrderHistory(
            authentication.getName(), storedStatus, from, until, symbol, storedFilter(side), storedFilter(instrumentType),
            page, pageSize));
    }

    @PatchMapping("/{orderId}/note")
    public ResponseEntity<?> updateNote(
            Authentication authentication,
            @PathVariable Long orderId,
            @Valid @RequestBody NotesRequest request) {
        return orderService.updateOrderNotes(authentication.getName(), orderId, request.notes())
            .<ResponseEntity<?>>map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                ApiErrorResponse.of("ORDER_NOT_FOUND", "Order not found.")));
    }

    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<?> cancel(Authentication authentication, @PathVariable Long orderId) {
        return ResponseEntity.ok(orderService.cancelOrder(authentication.getName(), orderId));
    }

    private String storedFilter(String value) {
        return value == null || value.isBlank() || "ALL".equalsIgnoreCase(value) ? null : value.trim();
    }

    private String storedStatus(String status) {
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) return null;
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "PENDING", "EXECUTED", "REJECTED", "CANCELLED" -> status.toUpperCase(Locale.ROOT);
            default -> null;
        };
    }

    public record NotesRequest(@NotNull @Size(max = 4000) String notes) {}
}
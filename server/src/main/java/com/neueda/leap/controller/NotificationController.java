package com.neueda.leap.controller;

import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.TradeNotificationService.Notification;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/yall/notifications")
public class NotificationController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final String SELECT_COLUMNS = """
            id, event_id, trade_id, order_id, title, message, stock_symbol, company_name, transaction_type,
            quantity, execution_price, total_value, currency, occurred_at, read_at
            """;

    public record NotificationPage(List<Notification> notifications, int unreadCount, boolean hasMore,
            boolean realTimeEnabled) {}

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final boolean realTimeEnabled;

    public NotificationController(
            JdbcTemplate jdbc,
            UserRepository users,
            @Value("${app.kafka.enabled:false}") boolean realTimeEnabled) {
        this.jdbc = jdbc;
        this.users = users;
        this.realTimeEnabled = realTimeEnabled;
    }

    @GetMapping
    public NotificationPage list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        if (page < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid notification page.");
        }
        Long userId = user(authentication).getId();
        long offset = (long) page * pageSize;
        List<Notification> results = jdbc.query("SELECT " + SELECT_COLUMNS + """
                FROM trade_notifications
                WHERE user_id = ?
                ORDER BY occurred_at DESC, id DESC
                LIMIT ? OFFSET ?
                """, (rs, row) -> new Notification(
                rs.getLong("id"), rs.getObject("event_id", java.util.UUID.class),
                rs.getLong("trade_id"), rs.getLong("order_id"), rs.getString("title"),
                rs.getString("message"), rs.getString("stock_symbol"), rs.getString("company_name"),
                rs.getString("transaction_type"),
                rs.getBigDecimal("quantity"), rs.getBigDecimal("execution_price"),
                rs.getBigDecimal("total_value"), rs.getString("currency"),
                instant(rs.getTimestamp("occurred_at")), instant(rs.getTimestamp("read_at"))),
                userId, pageSize + 1, offset);
        boolean hasMore = results.size() > pageSize;
        if (hasMore) results = results.subList(0, pageSize);
        Integer unread = jdbc.queryForObject(
                "SELECT COUNT(*) FROM trade_notifications WHERE user_id = ? AND read_at IS NULL",
                Integer.class, userId);
        return new NotificationPage(results, unread == null ? 0 : unread, hasMore, realTimeEnabled);
    }

    @PutMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@PathVariable long id, Authentication authentication) {
        Long userId = user(authentication).getId();
        int updated = jdbc.update("""
                UPDATE trade_notifications SET read_at = COALESCE(read_at, now())
                WHERE id = ? AND user_id = ?
                """, id, userId);
        if (updated == 0) throw notFound();
    }

    @PutMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markAllRead(Authentication authentication, @RequestParam(required = false) Long throughId) {
        Long userId = user(authentication).getId();
        if (throughId == null) {
            jdbc.update("UPDATE trade_notifications SET read_at = now() WHERE user_id = ? AND read_at IS NULL",
                    userId);
            return;
        }
        // Notifications created after the client's snapshot (higher ids) must stay unread.
        jdbc.update("""
                UPDATE trade_notifications SET read_at = now()
                WHERE user_id = ? AND read_at IS NULL AND id <= ?
                """, userId, throughId);
    }

    private User user(Authentication authentication) {
        return users.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found."));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found.");
    }
}

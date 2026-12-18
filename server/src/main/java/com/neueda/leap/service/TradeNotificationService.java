package com.neueda.leap.service;

import com.neueda.leap.kafka.TradeExecutedEvent;
import com.neueda.leap.repository.CompanyRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TradeNotificationService {

    public record Notification(
            Long id,
            UUID eventId,
            Long tradeId,
            Long orderId,
            String title,
            String message,
            String symbol,
            String companyName,
            String transactionType,
            BigDecimal quantity,
            BigDecimal executionPrice,
            BigDecimal totalValue,
            String currency,
            Instant occurredAt,
            Instant readAt) {}

    private final JdbcTemplate jdbc;
    private final CompanyRepository companies;

    public TradeNotificationService(JdbcTemplate jdbc, CompanyRepository companies) {
        this.jdbc = jdbc;
        this.companies = companies;
    }

    public Notification persist(Long userId, TradeExecutedEvent trade) {
        String title = trade.tradeType() == TradeExecutedEvent.TradeType.BUY
                ? "Purchase successful" : "Sale successful";
        String verb = trade.tradeType() == TradeExecutedEvent.TradeType.BUY ? "purchased" : "sold";
        String companyName = companies.findById(trade.stockSymbol()).map(company -> company.getName()).orElse(null);
        String asset = companyName == null ? trade.stockSymbol() : companyName + " (" + trade.stockSymbol() + ")";
        String message = "You " + verb + " " + quantity(trade.quantity()) + " "
                + (trade.quantity().compareTo(BigDecimal.ONE) == 0 ? "share" : "shares") + " of "
                + asset + " at " + money(trade.executionPrice(), trade.currency())
                + " per share. Total: " + money(trade.totalAmount(), trade.currency()) + ".";

        Long id = jdbc.query("""
                INSERT INTO trade_notifications
                    (event_id, trade_id, order_id, user_id, title, message, stock_symbol, company_name,
                     transaction_type, quantity, execution_price, total_value, currency, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                RETURNING id
                """, result -> result.next() ? result.getLong(1) : null,
                trade.eventId(), trade.tradeId(), trade.orderId(), userId, title, message, trade.stockSymbol(),
                companyName, trade.tradeType().name(), trade.quantity(), trade.executionPrice(), trade.totalAmount(),
                trade.currency(), Timestamp.from(trade.executionTimestamp()));

        return id == null ? null : new Notification(id, trade.eventId(), trade.tradeId(), trade.orderId(), title,
                message, trade.stockSymbol(), companyName, trade.tradeType().name(), trade.quantity(), trade.executionPrice(),
                trade.totalAmount(), trade.currency(), trade.executionTimestamp(), null);
    }

    private static String quantity(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String money(BigDecimal value, String currency) {
        NumberFormat format = NumberFormat.getCurrencyInstance(Locale.US);
        format.setCurrency(java.util.Currency.getInstance(currency));
        return format.format(value);
    }
}

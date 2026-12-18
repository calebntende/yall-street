package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TradeInsightGeneratorTest {

    private final PortfolioPositionRepository positions = mock(PortfolioPositionRepository.class);
    private final TradeHistoryRepository trades = mock(TradeHistoryRepository.class);
    private final TradeInsightGenerator generator = new TradeInsightGenerator(positions, trades);

    @Test
    void firstBuyUsesCommittedHoldingAndTradeAmount() {
        when(trades.countByUserIdAndIdLessThan(42L, 1L)).thenReturn(0L);
        when(positions.findByUserIdAndSymbol(42L, "AAPL"))
                .thenReturn(Optional.of(new PortfolioPosition(42L, "AAPL",
                        new BigDecimal("10"), new BigDecimal("250"))));

        assertEquals("You just completed your first investment in AAPL: 10 shares for $2,500.00. "
                        + "You now own 10 shares of AAPL. Your account balance and buying power have been updated.",
                generator.generate(event(TradeExecutedEvent.TradeType.BUY, "10", "2500")));
    }

    @Test
    void laterBuyAndSellUseCurrentHoldings() {
        when(trades.countByUserIdAndIdLessThan(42L, 1L)).thenReturn(1L);
        when(positions.findByUserIdAndSymbol(42L, "MSFT"))
                .thenReturn(Optional.of(new PortfolioPosition(42L, "MSFT",
                        new BigDecimal("3"), new BigDecimal("200"))));

        assertEquals("Your purchase of 2 shares of MSFT has been completed for $400.00. "
                        + "You now own 3 shares of MSFT. Your account balance, holdings, and buying power have been updated.",
                generator.generate(event(TradeExecutedEvent.TradeType.BUY, "MSFT", "2", "400")));
        assertEquals("Your sale of 1 share of MSFT has been completed for $200.00. The proceeds have been reflected "
                        + "in your account, and your remaining MSFT holdings are 3 shares.",
                generator.generate(event(TradeExecutedEvent.TradeType.SELL, "MSFT", "1", "200")));
    }

    private static TradeExecutedEvent event(TradeExecutedEvent.TradeType type, String quantity, String amount) {
        return event(type, type == TradeExecutedEvent.TradeType.BUY ? "AAPL" : "MSFT", quantity, amount);
    }

    private static TradeExecutedEvent event(
            TradeExecutedEvent.TradeType type, String symbol, String quantity, String amount) {
        return new TradeExecutedEvent(UUID.randomUUID(), TradeExecutedEvent.TYPE, TradeExecutedEvent.SCHEMA_VERSION,
                1L, 2L, 42L, 42L, symbol, type,
                new BigDecimal(quantity), new BigDecimal("200"), new BigDecimal(amount), "USD",
                Instant.parse("2026-12-01T10:00:00Z"), "correlation");
    }
}

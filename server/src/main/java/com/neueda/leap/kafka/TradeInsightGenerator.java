package com.neueda.leap.kafka;

import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Builds factual trade confirmations from committed trade and holdings data. */
@Component
public class TradeInsightGenerator {

    private final PortfolioPositionRepository positions;
    private final TradeHistoryRepository trades;

    public TradeInsightGenerator(PortfolioPositionRepository positions, TradeHistoryRepository trades) {
        this.positions = positions;
        this.trades = trades;
    }

    public String generate(TradeExecutedEvent event) {
        PortfolioPosition position = positions.findByUserIdAndSymbol(event.userId(), event.stockSymbol()).orElse(null);
        BigDecimal owned = position == null ? BigDecimal.ZERO : position.getQuantity();
        String total = NumberFormat.getCurrencyInstance(Locale.US).format(event.totalAmount());
        String symbol = event.stockSymbol();

        if (event.tradeType() == TradeExecutedEvent.TradeType.BUY
                && trades.countByUserIdAndIdLessThan(event.userId(), event.tradeId()) == 0) {
            return "You just completed your first investment in " + symbol + ": " + shares(event.quantity())
                    + " for " + total + ". You now own " + shares(owned) + " of " + symbol
                    + ". Your account balance and buying power have been updated.";
        }
        if (event.tradeType() == TradeExecutedEvent.TradeType.BUY) {
            return "Your purchase of " + shares(event.quantity()) + " of " + symbol + " has been completed for " + total
                    + ". You now own " + shares(owned) + " of " + symbol
                    + ". Your account balance, holdings, and buying power have been updated.";
        }
        return "Your sale of " + shares(event.quantity()) + " of " + symbol + " has been completed for " + total
                + ". The proceeds have been reflected in your account, and your remaining " + symbol
                + " holdings are " + shares(owned) + ".";
    }

    private static String quantity(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String shares(BigDecimal value) {
        return quantity(value) + (value.compareTo(BigDecimal.ONE) == 0 ? " share" : " shares");
    }
}

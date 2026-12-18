package com.neueda.leap.fauxnance;

import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.service.MarketHoursService;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/** Writes a real Fauxnance quote into a MarketQuote row and feeds the synthetic ticker and tick log. */
@Component
public class QuoteApplier {

    private final SyntheticTicker ticker;
    private final TickLog tickLog;

    public QuoteApplier(SyntheticTicker ticker, TickLog tickLog) {
        this.ticker = ticker;
        this.tickLog = tickLog;
    }

    public void apply(MarketQuote row, Quote quote) {
        ZoneId zone = MarketHoursService.MARKET_ZONE;
        LocalDateTime asOf = LocalDateTime.ofInstant(quote.asOf(), zone);
        row.applyRealQuote(quote.price(), quote.previousClose(), quote.changePercent(), asOf, asOf.toLocalDate());
        ticker.onRealQuote(row.getSymbol(), quote.price().doubleValue());
        tickLog.record(row.getSymbol(), quote.asOf().atZone(zone), quote.price());
    }
}

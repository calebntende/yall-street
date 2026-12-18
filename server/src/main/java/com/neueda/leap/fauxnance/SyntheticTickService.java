package com.neueda.leap.fauxnance;

import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.kafka.PriceTickProducer;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.ws.PriceStreamer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZonedDateTime;
import java.util.OptionalDouble;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Every second during market hours, shows a smoothed price between real quotes. Costs no API calls. */
@Service
public class SyntheticTickService {

    private final MarketQuoteRepository quotes;
    private final MarketHoursService marketHours;
    private final SyntheticTicker ticker;
    private final TickLog tickLog;
    private final PriceStreamer priceStreamer;
    private final PriceTickProducer tickProducer;

    public SyntheticTickService(MarketQuoteRepository quotes, MarketHoursService marketHours,
            SyntheticTicker ticker, TickLog tickLog, PriceStreamer priceStreamer,
            ObjectProvider<PriceTickProducer> tickProducer) {
        this.quotes = quotes;
        this.marketHours = marketHours;
        this.ticker = ticker;
        this.tickLog = tickLog;
        this.priceStreamer = priceStreamer;
        this.tickProducer = tickProducer.getIfAvailable();
    }

    /** With Kafka on, ticks go to prices.ticks and come back through PriceTickConsumer; otherwise push straight to STOMP. */
    private void emit(String symbol, BigDecimal price) {
        if (tickProducer == null || !tickProducer.publish(symbol, price)) priceStreamer.publish(symbol, price);
    }

    @Scheduled(fixedRate = 1000)
    @Transactional
    public void tick() {
        ZonedDateTime now = ZonedDateTime.now(MarketHoursService.MARKET_ZONE);
        boolean open = marketHours.isMarketOpenAt(now);
        for (MarketQuote quote : quotes.findAll()) {
            if (!open) {
                quote.freezeAtRealPrice();
                emit(quote.getSymbol(), quote.getCurrentPrice());
                continue;
            }
            if (!ticker.tracks(quote.getSymbol()) && quote.getRealPrice() != null) {
                ticker.onRealQuote(quote.getSymbol(), quote.getRealPrice().doubleValue());
            }
            OptionalDouble next = ticker.nextTick(quote.getSymbol());
            if (next.isEmpty()) continue;
            BigDecimal price = BigDecimal.valueOf(next.getAsDouble()).setScale(4, RoundingMode.HALF_UP);
            BigDecimal base = quote.getSessionOpenPrice();
            BigDecimal percent = base.signum() == 0 ? BigDecimal.ZERO
                    : price.subtract(base).divide(base, 8, RoundingMode.HALF_UP)
                            .multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP);
            quote.applySyntheticTick(price, percent, now.toLocalDateTime());
            tickLog.record(quote.getSymbol(), now, price);
            emit(quote.getSymbol(), quote.getCurrentPrice());
        }
    }
}

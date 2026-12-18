package com.neueda.leap.fauxnance;

import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import com.neueda.leap.fauxnance.FauxnanceModels.SymbolInfo;
import com.neueda.leap.model.Company;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Adds a symbol the user picked in search: verifies it in the Fauxnance registry (cached 24 h), then loads its first quote. */
@Service
public class SymbolTracker {

    private static final Duration VERIFY_TTL = Duration.ofHours(24);

    private record Verified(Optional<SymbolInfo> info, Instant at) {}

    private final FauxnanceClient client;
    private final ApiBudget budget;
    private final MarketQuoteRepository quotes;
    private final CompanyRepository companies;
    private final QuoteApplier applier;
    private final TransactionOperations transaction;
    private final Clock clock;
    private final Map<String, Verified> verified = new ConcurrentHashMap<>();

    public SymbolTracker(FauxnanceClient client, ApiBudget budget, MarketQuoteRepository quotes,
            CompanyRepository companies, QuoteApplier applier, TransactionOperations transaction, Clock clock) {
        this.client = client;
        this.budget = budget;
        this.quotes = quotes;
        this.companies = companies;
        this.applier = applier;
        this.transaction = transaction;
        this.clock = clock;
    }

    public Optional<MarketQuote> track(String symbol) {
        if (!client.configured()) return Optional.empty();
        Optional<SymbolInfo> info = verify(symbol);
        if (info.isEmpty() || !info.get().active() || !budget.tryAcquire(Purpose.ON_DEMAND)) return Optional.empty();
        try {
            Quote quote = client.quote(symbol);
            if (quote == null || quote.price() == null) return Optional.empty();
            return transaction.execute(status -> {
                MarketQuote row = quotes.findById(symbol).orElseGet(() -> new MarketQuote(symbol));
                applier.apply(row, quote);
                companies.findById(symbol).orElseGet(() ->
                        companies.save(new Company(symbol, info.get().name(), info.get().exchange(), info.get().type())));
                return Optional.of(quotes.save(row));
            });
        } catch (FauxnanceException e) {
            return Optional.empty();
        }
    }

    private Optional<SymbolInfo> verify(String symbol) {
        Verified cached = verified.get(symbol);
        if (cached != null && cached.at().plus(VERIFY_TTL).isAfter(clock.instant())) return cached.info();
        if (!budget.tryAcquire(Purpose.ON_DEMAND)) return Optional.empty();
        try {
            Optional<SymbolInfo> info = Optional.ofNullable(client.symbol(symbol));
            verified.put(symbol, new Verified(info, clock.instant()));
            return info;
        } catch (FauxnanceException e) {
            if (e.kind() == FauxnanceException.Kind.NOT_FOUND) {
                verified.put(symbol, new Verified(Optional.empty(), clock.instant()));
            }
            return Optional.empty();
        }
    }
}

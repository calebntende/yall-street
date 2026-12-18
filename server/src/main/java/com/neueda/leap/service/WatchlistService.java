package com.neueda.leap.service;

import com.neueda.leap.model.WatchlistSymbol;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.repository.WatchlistSymbolRepository;
import java.util.List;
import java.util.Locale;
import java.util.ArrayList;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WatchlistService {

    private static final int MAX_SYMBOLS = 4;
    private static final List<String> DEFAULT_SYMBOLS = List.of("GOOGL", "NVDA", "AAPL", "AMZN");
    private static final Pattern SYMBOL = Pattern.compile("[A-Z.\\-]{1,10}");

    private final WatchlistSymbolRepository watchlists;
    private final UserRepository users;

    public WatchlistService(WatchlistSymbolRepository watchlists, UserRepository users) {
        this.watchlists = watchlists;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public List<String> getSymbols(Long userId) {
        return watchlists.findAllByUserIdOrderByIdDesc(userId).stream()
                .map(WatchlistSymbol::getSymbol)
                .toList();
    }

    @Transactional
    public List<String> add(Long userId, String symbol) {
        lockUser(userId);
        String normalized = normalize(symbol);
        List<WatchlistSymbol> entries = new ArrayList<>(watchlists.findAllByUserIdOrderById(userId));
        if (entries.stream().anyMatch(entry -> entry.getSymbol().equals(normalized))) {
            return getSymbols(userId);
        }
        while (entries.size() >= MAX_SYMBOLS) {
            watchlists.deleteById(entries.remove(0).getId());
        }
        watchlists.save(new WatchlistSymbol(userId, normalized));
        return getSymbols(userId);
    }

    @Transactional
    public List<String> remove(Long userId, String symbol) {
        lockUser(userId);
        String normalized = normalize(symbol);
        watchlists.findAllByUserIdOrderById(userId).stream()
                .filter(entry -> entry.getSymbol().equals(normalized))
                .findFirst()
                .ifPresent(entry -> watchlists.deleteById(entry.getId()));
        return getSymbols(userId);
    }

    @Transactional
    public void initializeDefaults(Long userId) {
        lockUser(userId);
        if (!watchlists.findAllByUserIdOrderById(userId).isEmpty()) return;

        for (int i = DEFAULT_SYMBOLS.size() - 1; i >= 0; i--) {
            watchlists.save(new WatchlistSymbol(userId, DEFAULT_SYMBOLS.get(i)));
        }
    }

    private void lockUser(Long userId) {
        users.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static String normalize(String symbol) {
        String normalized = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (!SYMBOL.matcher(normalized).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid ticker symbol.");
        }
        return normalized;
    }
}

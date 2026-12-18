package com.neueda.leap.fauxnance;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Tracks which symbols users have looked at recently so the polling batch can prioritise them. */
@Component
public class VisibleSymbols {

    private static final Duration WINDOW = Duration.ofMinutes(2);

    private final Map<String, Instant> seen = new ConcurrentHashMap<>();
    private final Clock clock;

    public VisibleSymbols(Clock clock) {
        this.clock = clock;
    }

    public void touch(Collection<String> symbols) {
        Instant now = clock.instant();
        symbols.forEach(symbol -> seen.put(symbol, now));
    }

    public Set<String> recent() {
        Instant cutoff = clock.instant().minus(WINDOW);
        return seen.entrySet().stream().filter(entry -> entry.getValue().isAfter(cutoff))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}

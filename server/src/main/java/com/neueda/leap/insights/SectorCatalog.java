package com.neueda.leap.insights;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Symbol-to-sector mapping from the bundled {@code sectors.properties}. The platform stores no sector data, so
 * unknown symbols are reported as "Unclassified" rather than guessed.
 */
@Component
public class SectorCatalog {

    private static final Logger log = LoggerFactory.getLogger(SectorCatalog.class);
    private final Map<String, String> sectors = new HashMap<>();

    public SectorCatalog() {
        try (InputStream in = SectorCatalog.class.getResourceAsStream("/sectors.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                p.forEach((k, v) -> sectors.put(k.toString().toUpperCase(Locale.ROOT), v.toString().trim()));
            }
        } catch (IOException e) {
            log.warn("Could not load sectors.properties; every symbol will be Unclassified");
        }
    }

    public String sectorOf(String symbol) {
        if (symbol == null) return PortfolioAnalyticsCalculator.UNCLASSIFIED;
        return sectors.getOrDefault(symbol.toUpperCase(Locale.ROOT), PortfolioAnalyticsCalculator.UNCLASSIFIED);
    }
}

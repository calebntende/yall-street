package com.neueda.leap.assistant;

import com.neueda.leap.model.Company;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Pulls stock symbols, a market benchmark and a date range out of free text using regex, synonyms and fuzzy matching. */
@Component
public class EntityExtractor {

    public record Benchmark(String name, String proxy) {}

    /** {@code range} is one of 1W/1M/3M/1Y/5Y; {@code approximate} means the nearest supported window was used. */
    public record Entities(List<String> symbols, Benchmark benchmark, String range, boolean rangeExplicit, boolean approximate,
            boolean daily) {}

    static final String DEFAULT_RANGE = "1M";
    private static final Set<String> NOT_SYMBOLS = Set.of("I", "A", "AI", "US", "ETF", "PE", "OR", "AND", "VS", "MY", "OF", "THE", "IS", "TO", "IT");
    private static final Pattern UPPER = Pattern.compile("(?<![A-Za-z])\\$?([A-Z]{1,5})(?![A-Za-z])");
    private static final Pattern DOLLAR = Pattern.compile("\\$([A-Za-z]{1,5})\\b");
    private static final Pattern AMOUNT = Pattern.compile("(\\d+|a|one|two|three|four|five|six|seven|eight|nine|ten|twelve)\\s*(day|week|month|year|yr|quarter)s?\\b");
    private static final List<String> WORDS = List.of("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten");
    private static final Set<Integer> EXACT_DAYS = Set.of(7, 30, 31, 90, 91, 92, 93, 365, 366, 1825, 1826);

    private final MarketQuoteRepository quotes;
    private final CompanyRepository companies;

    public EntityExtractor(MarketQuoteRepository quotes, CompanyRepository companies) {
        this.quotes = quotes;
        this.companies = companies;
    }

    public Entities extract(String message) {
        String text = message.toLowerCase(Locale.ROOT);
        List<String> symbols = new ArrayList<>();
        Matcher m = UPPER.matcher(message);
        while (m.find()) add(symbols, m.group(1));
        m = DOLLAR.matcher(message);
        while (m.find()) add(symbols, m.group(1).toUpperCase(Locale.ROOT));
        addByCompanyName(symbols, text);

        String range = DEFAULT_RANGE;
        boolean explicit = false, approximate = false;
        Matcher a = AMOUNT.matcher(text);
        if (a.find()) {
            int n = a.group(1).chars().allMatch(Character::isDigit) ? Integer.parseInt(a.group(1)) : WORDS.indexOf(a.group(1)) + 1;
            if (a.group(1).equals("a")) n = 1;
            if (a.group(1).equals("twelve")) n = 12;
            int days = n * switch (a.group(2)) { case "day" -> 1; case "week" -> 7; case "month" -> 30; case "quarter" -> 91; default -> 365; };
            String[] names = {"1W", "1M", "3M", "1Y", "5Y"};
            int[] limits = {7, 31, 93, 366, 1830};
            range = "5Y";
            for (int i = 0; i < limits.length; i++) {
                if (days <= limits[i]) { range = names[i]; break; }
            }
            approximate = !EXACT_DAYS.contains(days);
            explicit = true;
        } else if (text.matches(".*\\b(week|weekly)\\b.*")) { range = "1W"; explicit = true; }
        else if (text.matches(".*\\b(month|monthly)\\b.*")) { range = "1M"; explicit = true; }
        else if (text.matches(".*\\b(quarter|quarterly)\\b.*")) { range = "3M"; explicit = true; }
        else if (text.matches(".*\\b(year|yearly|annual|12 months?|ytd)\\b.*")) { range = "1Y"; explicit = true; approximate = text.contains("ytd"); }
        else if (text.matches(".*\\b(decade|all time|long term|long-term)\\b.*")) { range = "5Y"; explicit = true; approximate = true; }

        boolean daily = text.matches(".*\\b(today|todays|today's|daily|day|tonight|now)\\b.*");
        return new Entities(List.copyOf(symbols), benchmark(text), range, explicit, approximate, daily && !explicit);
    }

    private static Benchmark benchmark(String text) {
        if (text.matches(".*(s&p|s & p|sp500|sp 500|spx|standard and poor).*")) return new Benchmark("S&P 500", "SPY");
        if (text.matches(".*\\b(dow|djia|dow jones)\\b.*")) return new Benchmark("Dow 30", "DIA");
        if (text.matches(".*\\b(nasdaq|nasdaq composite|ixic)\\b.*")) return new Benchmark("Nasdaq Composite", "QQQ");
        if (text.matches(".*\\b(russell|rut|small caps?)\\b.*")) return new Benchmark("Russell 2000", "IWM");
        return null;
    }

    private void add(List<String> symbols, String symbol) {
        if (!NOT_SYMBOLS.contains(symbol) && !symbols.contains(symbol) && quotes.existsById(symbol)) symbols.add(symbol);
    }

    /** "apple" or a typo like "aple" resolves to the company's symbol, using the first word of its name. */
    private void addByCompanyName(List<String> symbols, String text) {
        List<String> tokens = Fuzzy.tokens(text);
        for (Company c : companies.findAll()) {
            if (c.getName() == null) continue;
            String first = Fuzzy.tokens(c.getName()).stream().findFirst().orElse("");
            if (first.length() < 4) continue;
            boolean hit = tokens.stream().anyMatch(t -> t.length() >= 4 && (t.equals(first) || t.length() >= 5 && Fuzzy.distance(t, first) <= 1));
            if (hit && !symbols.contains(c.getSymbol())) symbols.add(c.getSymbol());
        }
    }
}

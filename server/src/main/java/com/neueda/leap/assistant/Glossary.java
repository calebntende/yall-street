package com.neueda.leap.assistant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Static financial-term definitions (general education, not account data). */
final class Glossary {

    record Entry(String term, String definition) {}

    private static final Map<List<String>, Entry> ENTRIES = new LinkedHashMap<>();

    private Glossary() {}

    private static void add(String term, String definition, String... aliases) {
        ENTRIES.put(List.of(aliases), new Entry(term, definition));
    }

    static {
        add("P/E ratio", "Price divided by earnings per share. It shows how much investors pay for each dollar of profit; a high P/E often signals growth expectations, a low one can signal value or concern.", "p/e", "pe ratio", "price to earnings", "price earnings");
        add("Market capitalization", "A company's share price multiplied by its shares outstanding. It is a quick measure of company size (large-, mid- or small-cap).", "market cap", "market capitalization", "marketcap");
        add("Dividend yield", "Annual dividends per share divided by the share price, shown as a percentage. It measures the cash income a stock pays relative to its price.", "dividend yield", "dividend", "dividends");
        add("ETF", "An exchange-traded fund holds a basket of assets and trades like a single stock. Index ETFs such as SPY or QQQ let you track a whole market with one purchase.", "etf", "etfs", "exchange traded fund");
        add("Diversification", "Spreading money across different stocks, sectors or asset types so that one holding's poor result does less damage to the whole portfolio.", "diversification", "diversify", "diversified");
        add("Concentration", "How much of a portfolio sits in a few holdings. This app measures it with the Herfindahl index: the sum of each holding's squared weight, where 1.0 means a single holding.", "concentration", "herfindahl", "hhi");
        add("Volatility", "How much a price swings around its average. Here it is the standard deviation of period-to-period changes; higher means a bumpier ride.", "volatility", "volatile");
        add("Drawdown", "The drop from a peak to a later low. Maximum drawdown is the worst such fall in a period, a common gauge of downside risk.", "drawdown", "max drawdown", "maximum drawdown");
        add("Buying power", "The money available to place new orders, which in this app is your cash balance.", "buying power", "purchasing power");
        add("Market order", "An order to buy or sell immediately at the best available price. It fills quickly but the exact price can differ from the last quote.", "market order");
        add("Limit order", "An order to buy or sell only at a price you set or better. It controls price but may not fill.", "limit order");
        add("S&P 500", "An index of about 500 large US companies, widely used as a benchmark for the US stock market. This app shows it through the SPY ETF proxy.", "s&p 500", "s&p", "sp500", "standard and poor");
        add("Dow Jones Industrial Average", "A price-weighted index of 30 large US companies. This app shows it through the DIA ETF proxy.", "dow jones", "dow 30", "djia", "the dow");
        add("Nasdaq Composite", "An index weighted toward technology and growth companies listed on the Nasdaq exchange. This app shows it through the QQQ ETF proxy.", "nasdaq");
        add("Russell 2000", "An index of about 2,000 US small-cap companies, often used to gauge small-company performance. This app shows it through the IWM ETF proxy.", "russell 2000", "russell", "small cap");
        add("Bull and bear markets", "A bull market is a sustained rise in prices (commonly 20% or more from a low); a bear market is a sustained fall of 20% or more from a high.", "bull market", "bear market", "bull", "bear");
        add("Gain/loss versus cost", "Current market value minus what you paid (quantity times your average price), also shown as a percentage of cost.", "gain loss", "unrealized", "unrealised", "profit and loss", "p&l", "pnl");
        add("Return", "The percentage change in price (or value) over a period: (end - start) / start.", "return", "returns", "total return");
        add("Benchmark", "A reference index used to judge performance. Beating the benchmark means doing better than the market segment it represents.", "benchmark", "outperform");
        add("Asset allocation", "How a portfolio is divided among holdings and cash, usually shown as a percentage weight for each.", "allocation", "asset allocation", "weight", "weights");
    }

    /** Finds the term a question is asking about; the longest matching alias wins and small typos are tolerated. */
    static Optional<Entry> find(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Entry best = null;
        int bestLength = 0;
        for (var e : ENTRIES.entrySet()) {
            for (String alias : e.getKey()) {
                boolean hit = Pattern.compile("(?<![a-z0-9])" + Pattern.quote(alias) + "(?![a-z0-9])").matcher(lower).find() || fuzzy(lower, alias);
                if (hit && alias.length() > bestLength) {
                    best = e.getValue();
                    bestLength = alias.length();
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean fuzzy(String text, String alias) {
        if (alias.length() < 6 || alias.contains(" ") || alias.contains("&") || alias.contains("/")) return false;
        return Fuzzy.tokens(text).stream().anyMatch(t -> t.length() >= 5 && Fuzzy.distance(t, alias) <= 1);
    }
}

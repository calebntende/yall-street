package com.neueda.leap.fauxnance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class SyntheticTickerTest {

    @Test
    void emitsNothingBeforeAnyRealPrice() {
        assertTrue(new SyntheticTicker().nextTick("AAPL").isEmpty());
    }

    @Test
    void withOneRealPriceItStaysOnThatPrice() {
        SyntheticTicker ticker = new SyntheticTicker();
        ticker.onRealQuote("AAPL", 100);
        for (int i = 0; i < 10; i++) assertEquals(100, ticker.nextTick("AAPL").getAsDouble(), 1e-9);
    }

    @Test
    void ticksBetweenRealQuotesMoveTowardTheLatestPrice() {
        SyntheticTicker ticker = new SyntheticTicker();
        ticker.onRealQuote("AAPL", 100);
        ticker.onRealQuote("AAPL", 104);
        double previous = ticker.nextTick("AAPL").getAsDouble();
        for (int i = 0; i < 29; i++) {
            double next = ticker.nextTick("AAPL").getAsDouble();
            assertTrue(next >= previous - 1e-9, "must not move away from the latest price");
            previous = next;
        }
        assertTrue(previous <= 104 + 1e-9);
    }

    @Test
    void convergesToTheLatestRealPrice() {
        SyntheticTicker ticker = new SyntheticTicker();
        for (double price : new double[] {100, 101, 99, 103, 108}) ticker.onRealQuote("AAPL", price);
        OptionalDouble last = OptionalDouble.empty();
        for (int i = 0; i < SyntheticTicker.CONVERGE_TICKS; i++) last = ticker.nextTick("AAPL");
        assertEquals(108, last.getAsDouble(), 1e-9);
    }

    @Test
    void blendsSmoothlyWhenANewQuoteArrives() {
        SyntheticTicker ticker = new SyntheticTicker();
        ticker.onRealQuote("AAPL", 100);
        for (int i = 0; i < 40; i++) ticker.nextTick("AAPL");
        double before = ticker.nextTick("AAPL").getAsDouble();
        ticker.onRealQuote("AAPL", 110);
        double first = ticker.nextTick("AAPL").getAsDouble();
        assertTrue(Math.abs(first - before) < 10, "no jump straight to the new price");
        assertTrue(first >= before);
    }

    @Test
    void symbolsAreIndependent() {
        SyntheticTicker ticker = new SyntheticTicker();
        ticker.onRealQuote("AAPL", 100);
        assertTrue(ticker.nextTick("MSFT").isEmpty());
    }
}

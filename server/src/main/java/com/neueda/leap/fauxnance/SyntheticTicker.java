package com.neueda.leap.fauxnance;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Produces one smoothed price per call between real quotes: a moving average of the recent real prices that
 * eases toward the latest real price, and blends in from the last emitted value when a new quote arrives.
 * It is deterministic and never calls the API.
 */
public class SyntheticTicker {

    static final int WINDOW = 5;
    /** Ticks (seconds) over which the output blends from its previous value to the new target. */
    static final int BLEND_TICKS = 5;
    /** Ticks after which the output has fully converged on the latest real price (the poll interval). */
    static final int CONVERGE_TICKS = 30;

    private static final class State {
        final Deque<Double> reals = new ArrayDeque<>();
        double latest;
        double carry;
        double lastEmitted;
        boolean emitted;
        int ticksSinceQuote;
    }

    private final Map<String, State> states = new HashMap<>();

    public synchronized void onRealQuote(String symbol, double price) {
        State state = states.computeIfAbsent(symbol, key -> new State());
        boolean first = state.reals.isEmpty();
        double previous = state.latest;
        state.reals.addLast(price);
        if (state.reals.size() > WINDOW) state.reals.removeFirst();
        state.latest = price;
        state.carry = state.emitted ? state.lastEmitted : first ? price : previous;
        state.ticksSinceQuote = 0;
    }

    public synchronized boolean tracks(String symbol) {
        return states.containsKey(symbol);
    }

    /** Next synthetic price, or empty when no real price has been seen yet. */
    public synchronized OptionalDouble nextTick(String symbol) {
        State state = states.get(symbol);
        if (state == null || state.reals.isEmpty()) return OptionalDouble.empty();
        state.ticksSinceQuote++;
        double average = state.reals.stream().mapToDouble(Double::doubleValue).average().orElse(state.latest);
        double progress = Math.min(1.0, (double) state.ticksSinceQuote / CONVERGE_TICKS);
        double eased = progress * progress * (3 - 2 * progress);
        double target = average + (state.latest - average) * eased;
        double blend = Math.min(1.0, (double) state.ticksSinceQuote / BLEND_TICKS);
        double price = state.carry + (target - state.carry) * blend;
        state.lastEmitted = price;
        state.emitted = true;
        return OptionalDouble.of(price);
    }
}

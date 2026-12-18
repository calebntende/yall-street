package com.neueda.leap.fauxnance;

import java.time.LocalDate;

/** Persists how many Fauxnance calls were made on each America/New_York day. */
public interface UsageStore {

    int calls(LocalDate day);

    /** Atomically adds one call only if the day's total is below {@code cap}; returns whether it was reserved. */
    boolean tryIncrement(LocalDate day, int cap);

    /** Sets the day's total to at least {@code calls} (used to sync with the server's own counter). */
    void raiseTo(LocalDate day, int calls);
}

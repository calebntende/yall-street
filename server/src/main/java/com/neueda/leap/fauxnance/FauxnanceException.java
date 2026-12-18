package com.neueda.leap.fauxnance;

/** A failed Fauxnance call, classified so callers can decide whether to fall back to cached data. */
public class FauxnanceException extends RuntimeException {

    public enum Kind { UNAUTHORIZED, RATE_LIMITED, NOT_FOUND, BAD_REQUEST, UPSTREAM, TIMEOUT, BACKFILL_IN_PROGRESS, BAD_RESPONSE }

    private final Kind kind;
    private final int status;

    public FauxnanceException(Kind kind, int status, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.status = status;
    }

    public FauxnanceException(Kind kind, int status, String message) {
        this(kind, status, message, null);
    }

    public Kind kind() { return kind; }
    public int status() { return status; }
}

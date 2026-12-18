// EXCEPTIONS: stock lookup errors; GlobalExceptionHandler returns them as {code, message, details}.
package com.neueda.leap.exception;

import org.springframework.http.HttpStatus;

public class StockException extends RuntimeException {

    public enum Code { INVALID_SYMBOL, INVALID_RANGE, SYMBOL_NOT_FOUND }

    private final Code code;
    private final HttpStatus status;
    private final String details;

    public StockException(Code code, HttpStatus status, String message, String details) {
        super(message);
        this.code = code;
        this.status = status;
        this.details = details;
    }

    public Code getCode() { return code; }
    public HttpStatus getStatus() { return status; }
    public String getDetails() { return details; }
}

package com.neueda.leap.exception;

public record ApiErrorResponse(
        String code,
        String message,
        String details,
        String orderId,
        String status) {

    public static ApiErrorResponse of(String code, String message) {
        return new ApiErrorResponse(code, message, null, null, null);
    }

    public static ApiErrorResponse withDetails(String code, String message, String details) {
        return new ApiErrorResponse(code, message, details, null, null);
    }
}
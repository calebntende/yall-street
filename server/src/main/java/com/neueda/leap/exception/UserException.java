// EXCEPTIONS: small custom errors the service throws; GlobalExceptionHandler turns them into HTTP codes.
package com.neueda.leap.exception;

public class UserException extends RuntimeException {

    public enum Type { USERNAME_TAKEN, EMAIL_TAKEN, BAD_CREDENTIALS, NOT_FOUND, FORBIDDEN, INVALID_REQUEST }

    private final Type type;

    public UserException(Type type, String message) {
        super(message);
        this.type = type;
    }

    public Type getType() {
        return type;
    }
}

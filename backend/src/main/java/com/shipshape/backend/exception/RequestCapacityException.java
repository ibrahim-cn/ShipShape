package com.shipshape.backend.exception;

public class RequestCapacityException extends RuntimeException {
    public RequestCapacityException(String message) {
        super(message);
    }
}

package com.apexpulse.market.exception;

/** Thrown when an order request fails validation (invalid quantity, limit price, or fields). */
public class InvalidOrderException extends MarketException {
    public InvalidOrderException(String message) {
        super("INVALID_ORDER", 400, message);
    }
}

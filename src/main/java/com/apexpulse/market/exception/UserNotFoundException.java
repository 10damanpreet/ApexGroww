package com.apexpulse.market.exception;

/** Thrown when a requested trader account ID or username cannot be located. */
public class UserNotFoundException extends MarketException {
    public UserNotFoundException(long userId) {
        super("USER_NOT_FOUND", 404, "Trader account not found with ID: " + userId);
    }

    public UserNotFoundException(String username) {
        super("USER_NOT_FOUND", 404, "Trader account not found: " + username);
    }
}

package com.apexpulse.market.exception;

/** Thrown when creating a trader account with a username that already exists. */
public class DuplicateUserException extends MarketException {
    public DuplicateUserException(String username) {
        super("DUPLICATE_USER", 409, "A trader account already exists with username: " + username);
    }
}

package com.apexpulse.market.exception;

/** Thrown when a JDBC or database transaction operation fails. */
public class PersistenceException extends MarketException {
    public PersistenceException(String message, Throwable cause) {
        super("DATABASE_ERROR", 500, message, cause);
    }
}

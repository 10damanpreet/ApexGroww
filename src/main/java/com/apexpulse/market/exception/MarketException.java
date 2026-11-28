package com.apexpulse.market.exception;

/**
 * Base checked exception for all domain, trading, persistence, and I/O errors
 * in the stock market simulation system.
 */
public class MarketException extends Exception {
    private final String errorCode;
    private final int httpStatus;

    public MarketException(String errorCode, int httpStatus, String message) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
    }

    public MarketException(String errorCode, int httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}

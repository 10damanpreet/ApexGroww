package com.apexpulse.market.exception;

/** Thrown when trading is attempted while the market simulator is paused or closed. */
public class MarketClosedException extends MarketException {
    public MarketClosedException(String message) {
        super("MARKET_PAUSED", 409, message);
    }
}

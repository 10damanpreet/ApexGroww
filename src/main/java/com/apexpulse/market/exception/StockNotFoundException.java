package com.apexpulse.market.exception;

/** Thrown when a requested ticker symbol does not exist in the market registry. */
public class StockNotFoundException extends MarketException {
    public StockNotFoundException(String symbol) {
        super("STOCK_NOT_FOUND", 404, "Stock symbol not found: " + symbol);
    }
}

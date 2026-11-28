package com.apexpulse.market.exception;

/** Thrown when a SELL order requests more shares than the trader currently holds. */
public class InsufficientSharesException extends MarketException {
    private final String symbol;
    private final int requested;
    private final int owned;

    public InsufficientSharesException(String symbol, int requested, int owned) {
        super("INSUFFICIENT_SHARES", 400,
                String.format("Insufficient shares of %s: requested %d, owned %d", symbol, requested, owned));
        this.symbol = symbol;
        this.requested = requested;
        this.owned = owned;
    }

    public String getSymbol() {
        return symbol;
    }

    public int getRequested() {
        return requested;
    }

    public int getOwned() {
        return owned;
    }
}

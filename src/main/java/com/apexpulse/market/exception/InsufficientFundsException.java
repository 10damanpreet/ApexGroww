package com.apexpulse.market.exception;

import java.math.BigDecimal;

/** Thrown when a BUY order exceeds the trader's available cash balance. */
public class InsufficientFundsException extends MarketException {
    private final BigDecimal required;
    private final BigDecimal available;

    public InsufficientFundsException(BigDecimal required, BigDecimal available) {
        super("INSUFFICIENT_FUNDS", 400,
                String.format("Insufficient buying power: required $%s, available $%s",
                        required.toPlainString(), available.toPlainString()));
        this.required = required;
        this.available = available;
    }

    public BigDecimal getRequired() {
        return required;
    }

    public BigDecimal getAvailable() {
        return available;
    }
}

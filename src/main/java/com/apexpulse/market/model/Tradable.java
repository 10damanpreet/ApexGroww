package com.apexpulse.market.model;

import java.math.BigDecimal;

/**
 * Contract for any financial instrument tradable on the exchange.
 */
public interface Tradable {
    String getSymbol();

    String getDisplayName();

    String getSector();

    BigDecimal getCurrentPrice();

    BigDecimal getPreviousClose();

    BigDecimal getChangeAmount();

    BigDecimal getChangePercent();
}

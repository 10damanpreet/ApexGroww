package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Trader's mutual fund units holding valued at live AMFI NAV. */
public record MutualFundHolding(
        String schemeCode,
        String schemeName,
        String category,
        BigDecimal units,
        BigDecimal avgNav,
        BigDecimal currentNav,
        BigDecimal investedAmount,
        BigDecimal currentValue,
        BigDecimal returnsAmount,
        BigDecimal returnsPercent
) {
}

package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Single point on the Groww-style Investment vs Current Portfolio Value chart. */
public record PortfolioHistoryPoint(
        Instant timestamp,
        String label,
        BigDecimal investedValue,
        BigDecimal currentValue,
        BigDecimal returnsValue,
        BigDecimal returnsPercent
) {
}

package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Live market benchmark index snapshot (e.g., NIFTY 50, SENSEX, NIFTY BANK). */
public record MarketIndexQuote(
        String symbol,
        String name,
        BigDecimal value,
        BigDecimal changeAmount,
        BigDecimal changePercent,
        Instant updatedAt
) {
}

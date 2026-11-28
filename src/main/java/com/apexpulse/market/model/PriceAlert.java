package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Real-time price alert rule persisted in H2 and evaluated asynchronously on market ticks. */
public record PriceAlert(
        long id,
        long userId,
        String symbol,
        String conditionType,
        BigDecimal targetValue,
        String status,
        BigDecimal triggeredPrice,
        Instant createdAt,
        Instant triggeredAt
) {
}

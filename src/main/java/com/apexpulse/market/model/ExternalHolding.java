package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** User-tracked real portfolio holding from external brokers (Zerodha, Groww, Upstox) without spending wallet cash. */
public record ExternalHolding(
        long id,
        long userId,
        String symbol,
        String brokerName,
        int quantity,
        BigDecimal avgBuyPrice,
        String buyDate,
        BigDecimal currentPrice,
        BigDecimal marketValue,
        BigDecimal investedValue,
        BigDecimal unrealizedPnl,
        BigDecimal unrealizedPnlPercent,
        Instant createdAt
) {
}

package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Immutable OHLCV candlestick / tick snapshot for price charting. */
public record PriceTick(
        Instant timestamp,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        long volume
) {
}

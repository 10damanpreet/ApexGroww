package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** FIFO tax lot representing a specific CNC BUY batch with unit cost inclusive of statutory buy charges. */
public record TaxLot(
        long id,
        long userId,
        String symbol,
        int originalQty,
        int remainingQty,
        BigDecimal unitCostWithCharges,
        Instant acquiredAt
) {
}

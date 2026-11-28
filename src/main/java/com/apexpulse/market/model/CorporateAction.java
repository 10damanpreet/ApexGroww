package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Corporate action event (Dividend payout, Stock Split ratio, or Bonus share ratio) for holdings accuracy. */
public record CorporateAction(
        long id,
        String symbol,
        String actionType,
        BigDecimal ratioOrAmount,
        String exDate,
        String description,
        boolean applied
) {
}

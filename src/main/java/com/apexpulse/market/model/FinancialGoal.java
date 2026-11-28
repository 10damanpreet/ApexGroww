package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Goal-based financial planning target (Retirement, Home, Education, Wealth) linked to SIP projections. */
public record FinancialGoal(
        long id,
        long userId,
        String goalName,
        String category,
        BigDecimal targetAmount,
        int targetYears,
        double expectedReturnPct,
        BigDecimal monthlySipContribution,
        BigDecimal currentSaved,
        Instant createdAt
) {
}

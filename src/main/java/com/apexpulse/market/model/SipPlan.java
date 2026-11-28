package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Active or paused Systematic Investment Plan (SIP) persisted in H2 JDBC. */
public record SipPlan(
        long id,
        long userId,
        String schemeCode,
        String schemeName,
        BigDecimal monthlyAmount,
        int sipDay,
        int installmentsPaid,
        String status,
        String nextRunDate,
        Instant createdAt
) {
}

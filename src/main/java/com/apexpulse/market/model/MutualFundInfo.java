package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.util.List;

/** Indian Mutual Fund scheme details with real AMFI NAV & historical return CAGR. */
public record MutualFundInfo(
        String schemeCode,
        String schemeName,
        String fundHouse,
        String category,
        BigDecimal nav,
        String navDate,
        double return1Y,
        double return3Y,
        double return5Y,
        double expenseRatio,
        String riskLevel,
        int minSipAmount,
        List<NavPoint> navHistory
) {
    public record NavPoint(String date, double nav) {
    }
}

package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.util.List;

/** Complete Groww-style portfolio valuation summary including available vs reserved margin, XIRR, and P&L. */
public record PortfolioSummary(
        UserAccount.UserAccountSnapshot user,
        BigDecimal cashBalance,
        BigDecimal reservedCash,
        BigDecimal availableCashBalance,
        BigDecimal investedValue,
        BigDecimal totalEquity,
        BigDecimal totalCostBasis,
        BigDecimal totalUnrealizedPnl,
        BigDecimal totalUnrealizedPnlPercent,
        BigDecimal totalRealizedPnl,
        BigDecimal dayChangeValue,
        BigDecimal dayChangePercent,
        double xirrPercent,
        double benchmarkNiftyPercent,
        double alphaPercent,
        BigDecimal totalChargesPaid,
        List<PortfolioPosition> positions,
        List<TransactionRecord> pendingOrders
) {
    public PortfolioSummary(
            UserAccount.UserAccountSnapshot user, BigDecimal cashBalance, BigDecimal investedValue,
            BigDecimal totalEquity, BigDecimal totalCostBasis, BigDecimal totalUnrealizedPnl,
            BigDecimal totalUnrealizedPnlPercent, BigDecimal totalRealizedPnl,
            BigDecimal dayChangeValue, BigDecimal dayChangePercent,
            List<PortfolioPosition> positions, List<TransactionRecord> pendingOrders
    ) {
        this(user, cashBalance, BigDecimal.ZERO, cashBalance, investedValue, totalEquity, totalCostBasis,
                totalUnrealizedPnl, totalUnrealizedPnlPercent, totalRealizedPnl, dayChangeValue, dayChangePercent,
                0.0, 0.0, 0.0, BigDecimal.ZERO, positions, pendingOrders);
    }

    public PortfolioSummary(
            UserAccount.UserAccountSnapshot user, BigDecimal cashBalance, BigDecimal investedValue,
            BigDecimal totalEquity, BigDecimal totalCostBasis, BigDecimal totalUnrealizedPnl,
            BigDecimal totalUnrealizedPnlPercent, BigDecimal totalRealizedPnl,
            BigDecimal dayChangeValue, BigDecimal dayChangePercent,
            double xirrPercent, double benchmarkNiftyPercent, double alphaPercent, BigDecimal totalChargesPaid,
            List<PortfolioPosition> positions, List<TransactionRecord> pendingOrders
    ) {
        this(user, cashBalance,
                user != null && user.reservedCash() != null ? user.reservedCash() : BigDecimal.ZERO,
                user != null && user.availableCashBalance() != null ? user.availableCashBalance() : cashBalance,
                investedValue, totalEquity, totalCostBasis, totalUnrealizedPnl, totalUnrealizedPnlPercent,
                totalRealizedPnl, dayChangeValue, dayChangePercent, xirrPercent, benchmarkNiftyPercent, alphaPercent,
                totalChargesPaid, positions, pendingOrders);
    }
}

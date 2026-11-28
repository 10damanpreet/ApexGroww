package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * Results of a multi-threaded simultaneous trading stress test verifying
 * lock synchronization and JDBC ledger consistency.
 */
public record ConcurrencyReport(
        long userId,
        List<String> symbolsTested,
        int threadCount,
        int ordersPerThread,
        int totalAttempted,
        int filledCount,
        int rejectedCount,
        long durationMs,
        double throughputPerSec,
        BigDecimal initialCash,
        BigDecimal finalCash,
        BigDecimal expectedCashFromLedger,
        boolean cashReconciled,
        boolean nonNegativeBalancesVerified,
        boolean integrityVerified,
        List<String> sampleThreadTraces
) {
}

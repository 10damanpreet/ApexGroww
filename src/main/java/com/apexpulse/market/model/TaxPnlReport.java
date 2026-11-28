package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** FIFO STCG / LTCG Tax P&L breakdown covering both Equity and Mutual Funds, dividends, XIRR, and benchmark Alpha. */
public record TaxPnlReport(
        long userId,
        String financialYear,
        BigDecimal stcgProfit,
        BigDecimal ltcgProfit,
        BigDecimal mfStcgProfit,
        BigDecimal mfLtcgProfit,
        BigDecimal intradaySpeculativePnl,
        BigDecimal totalChargesPaid,
        BigDecimal dividendIncome,
        BigDecimal estimatedStcgTax,
        BigDecimal estimatedLtcgTax,
        BigDecimal estimatedMfTax,
        double xirrPercent,
        double benchmarkNiftyPercent,
        double alphaPercent,
        List<TaxMatchEntry> entries,
        List<TaxMatchEntry> mfEntries
) {
    public TaxPnlReport(
            long userId, String financialYear, BigDecimal stcgProfit, BigDecimal ltcgProfit,
            BigDecimal intradaySpeculativePnl, BigDecimal totalChargesPaid, BigDecimal dividendIncome,
            BigDecimal estimatedStcgTax, BigDecimal estimatedLtcgTax,
            double xirrPercent, double benchmarkNiftyPercent, double alphaPercent,
            List<TaxMatchEntry> entries
    ) {
        this(userId, financialYear, stcgProfit, ltcgProfit, BigDecimal.ZERO, BigDecimal.ZERO,
                intradaySpeculativePnl, totalChargesPaid, dividendIncome, estimatedStcgTax,
                estimatedLtcgTax, BigDecimal.ZERO, xirrPercent, benchmarkNiftyPercent, alphaPercent,
                entries, List.of());
    }

    public record TaxMatchEntry(
            String symbol,
            int quantity,
            Instant buyDate,
            Instant sellDate,
            long holdingDays,
            String category,
            BigDecimal buyValueWithCharges,
            BigDecimal sellValueNetOfCharges,
            BigDecimal gainOrLoss
    ) {
    }
}

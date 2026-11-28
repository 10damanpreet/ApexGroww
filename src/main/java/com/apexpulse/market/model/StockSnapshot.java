package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Thread-safe immutable view of a stock emitted over REST and SSE streams.
 */
public record StockSnapshot(
        String symbol,
        String companyName,
        String sector,
        String currency,
        String exchange,
        BigDecimal currentPrice,
        BigDecimal previousClose,
        BigDecimal dayOpen,
        BigDecimal dayHigh,
        BigDecimal dayLow,
        BigDecimal fiftyTwoWeekHigh,
        BigDecimal fiftyTwoWeekLow,
        BigDecimal changeAmount,
        BigDecimal changePercent,
        BigDecimal bidPrice,
        BigDecimal askPrice,
        long volume,
        double volatility,
        double drift,
        double marketCapBillions,
        Instant updatedAt,
        List<BigDecimal> sparkline,
        StockFundamentals fundamentals
) {
    public StockSnapshot(
            String symbol, String companyName, String sector, String currency, String exchange,
            BigDecimal currentPrice, BigDecimal previousClose, BigDecimal dayOpen, BigDecimal dayHigh,
            BigDecimal dayLow, BigDecimal fiftyTwoWeekHigh, BigDecimal fiftyTwoWeekLow,
            BigDecimal changeAmount, BigDecimal changePercent, BigDecimal bidPrice, BigDecimal askPrice,
            long volume, double volatility, double drift, double marketCapBillions,
            Instant updatedAt, List<BigDecimal> sparkline
    ) {
        this(symbol, companyName, sector, currency, exchange, currentPrice, previousClose, dayOpen, dayHigh, dayLow,
                fiftyTwoWeekHigh, fiftyTwoWeekLow, changeAmount, changePercent, bidPrice, askPrice, volume, volatility,
                drift, marketCapBillions, updatedAt, sparkline,
                StockFundamentals.baselineForSector(symbol, sector, currentPrice != null ? currentPrice.doubleValue() : 100.0));
    }
}

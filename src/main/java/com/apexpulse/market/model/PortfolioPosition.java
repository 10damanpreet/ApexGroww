package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Immutable view of a single stock position in a trader's portfolio, including blocked shares for pending SELLs. */
public record PortfolioPosition(
        String symbol,
        String companyName,
        String sector,
        int quantity,
        int reservedQuantity,
        int availableQuantity,
        BigDecimal averageCostBasis,
        BigDecimal currentPrice,
        BigDecimal marketValue,
        BigDecimal totalCost,
        BigDecimal unrealizedPnl,
        BigDecimal unrealizedPnlPercent,
        BigDecimal dayChangeValue
) {
    public PortfolioPosition(
            String symbol, String companyName, String sector, int quantity,
            BigDecimal averageCostBasis, BigDecimal currentPrice, BigDecimal marketValue,
            BigDecimal totalCost, BigDecimal unrealizedPnl, BigDecimal unrealizedPnlPercent,
            BigDecimal dayChangeValue
    ) {
        this(symbol, companyName, sector, quantity, 0, quantity, averageCostBasis, currentPrice,
                marketValue, totalCost, unrealizedPnl, unrealizedPnlPercent, dayChangeValue);
    }
}

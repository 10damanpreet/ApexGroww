package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Abstract base class for financial assets demonstrating encapsulation and shared valuation behavior.
 */
public abstract class Asset implements Tradable {
    protected final String symbol;
    protected final String displayName;
    protected final String sector;
    protected BigDecimal previousClose;
    protected BigDecimal currentPrice;

    protected Asset(String symbol, String displayName, String sector,
                    BigDecimal previousClose, BigDecimal currentPrice) {
        this.symbol = normalizeSymbol(symbol);
        this.displayName = Objects.requireNonNull(displayName, "displayName must not be null").trim();
        this.sector = Objects.requireNonNull(sector, "sector must not be null").trim();
        this.previousClose = validatePositivePrice(previousClose, "previousClose");
        this.currentPrice = validatePositivePrice(currentPrice, "currentPrice");
    }

    public static String normalizeSymbol(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            throw new IllegalArgumentException("Ticker symbol must not be blank");
        }
        return rawSymbol.trim().toUpperCase();
    }

    protected static BigDecimal validatePositivePrice(BigDecimal price, String fieldName) {
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException(fieldName + " must be positive");
        }
        return price.setScale(2, RoundingMode.HALF_UP);
    }

    @Override
    public String getSymbol() {
        return symbol;
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public String getSector() {
        return sector;
    }

    @Override
    public BigDecimal getPreviousClose() {
        return previousClose;
    }

    @Override
    public BigDecimal getCurrentPrice() {
        return currentPrice;
    }

    @Override
    public BigDecimal getChangeAmount() {
        return getCurrentPrice().subtract(getPreviousClose()).setScale(2, RoundingMode.HALF_UP);
    }

    @Override
    public BigDecimal getChangePercent() {
        BigDecimal prev = getPreviousClose();
        if (prev.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return getChangeAmount()
                .multiply(BigDecimal.valueOf(100))
                .divide(prev, 2, RoundingMode.HALF_UP);
    }
}

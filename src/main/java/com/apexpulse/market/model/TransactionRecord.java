package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Immutable record representing a submitted, pending, filled, or rejected trade order. */
public record TransactionRecord(
        long id,
        long userId,
        String username,
        String symbol,
        OrderSide side,
        OrderType orderType,
        ProductType productType,
        OrderValidity validity,
        int quantity,
        BigDecimal limitPrice,
        BigDecimal executedPrice,
        BigDecimal totalAmount,
        BigDecimal realizedPnl,
        ChargesBreakdown charges,
        BigDecimal netAmount,
        BigDecimal reservedAmount,
        OrderStatus status,
        String threadName,
        String note,
        Instant timestamp
) {
    public TransactionRecord(
            long id, long userId, String username, String symbol, OrderSide side, OrderType orderType,
            ProductType productType, OrderValidity validity, int quantity, BigDecimal limitPrice,
            BigDecimal executedPrice, BigDecimal totalAmount, BigDecimal realizedPnl,
            ChargesBreakdown charges, BigDecimal netAmount, OrderStatus status,
            String threadName, String note, Instant timestamp
    ) {
        this(id, userId, username, symbol, side, orderType, productType, validity, quantity, limitPrice,
                executedPrice, totalAmount, realizedPnl, charges, netAmount, BigDecimal.ZERO, status, threadName, note, timestamp);
    }

    public TransactionRecord(
            long id, long userId, String username, String symbol, OrderSide side, OrderType orderType,
            int quantity, BigDecimal limitPrice, BigDecimal executedPrice, BigDecimal totalAmount,
            BigDecimal realizedPnl, OrderStatus status, String threadName, String note, Instant timestamp
    ) {
        this(id, userId, username, symbol, side, orderType, ProductType.CNC, OrderValidity.DAY,
                quantity, limitPrice, executedPrice, totalAmount, realizedPnl,
                ChargesBreakdown.zero(totalAmount), totalAmount, BigDecimal.ZERO, status, threadName, note, timestamp);
    }
}

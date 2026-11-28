package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Incoming trade order command from API or concurrent simulation bots. */
public record TradeRequest(
        long userId,
        String symbol,
        OrderSide side,
        OrderType orderType,
        int quantity,
        BigDecimal limitPrice,
        ProductType productType,
        OrderValidity validity
) {
    public TradeRequest(
            long userId,
            String symbol,
            OrderSide side,
            OrderType orderType,
            int quantity,
            BigDecimal limitPrice
    ) {
        this(userId, symbol, side, orderType, quantity, limitPrice, ProductType.CNC, OrderValidity.DAY);
    }

    public ProductType effectiveProduct() {
        return productType != null ? productType : ProductType.CNC;
    }

    public OrderValidity effectiveValidity() {
        return validity != null ? validity : OrderValidity.DAY;
    }
}

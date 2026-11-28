package com.apexpulse.market.engine;

import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.ProductType;

import java.math.BigDecimal;

/** Strategy interface for computing regulatory brokerage, taxes, and exchange/depository fees. */
public interface ChargesCalculator {
    ChargesBreakdown calculate(OrderSide side, ProductType product, String exchange, BigDecimal price, int quantity);

    default ChargesBreakdown calculate(OrderSide side, ProductType product, String exchange,
                                       BigDecimal price, int quantity, MarketRulesConfig rules) {
        return calculate(side, product, exchange, price, quantity);
    }
}

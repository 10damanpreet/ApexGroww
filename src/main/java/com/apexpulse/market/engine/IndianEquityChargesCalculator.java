package com.apexpulse.market.engine;

import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.ProductType;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Config-driven Indian NSE/BSE equity charges strategy backed by effective-dated MarketRulesConfig
 * (falls back seamlessly to standard FY rates when called without DB config).
 */
public class IndianEquityChargesCalculator implements ChargesCalculator {

    @Override
    public ChargesBreakdown calculate(OrderSide side, ProductType product, String exchange, BigDecimal price, int quantity) {
        return calculate(side, product, exchange, price, quantity, MarketRulesConfig.defaults());
    }

    @Override
    public ChargesBreakdown calculate(OrderSide side, ProductType product, String exchange,
                                      BigDecimal price, int quantity, MarketRulesConfig rules) {
        if (price == null || quantity <= 0 || price.compareTo(BigDecimal.ZERO) <= 0) {
            return ChargesBreakdown.zero(BigDecimal.ZERO);
        }
        MarketRulesConfig cfg = rules != null ? rules : MarketRulesConfig.defaults();
        ProductType prod = product != null ? product : ProductType.CNC;
        BigDecimal gross = price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);

        BigDecimal brokerage = prod == ProductType.MIS
                ? gross.multiply(cfg.misBrokerageRate()).min(cfg.misBrokerageCap()).setScale(2, RoundingMode.HALF_UP)
                : gross.multiply(cfg.cncBrokerageRate()).setScale(2, RoundingMode.HALF_UP);

        BigDecimal sttRate = prod == ProductType.CNC
                ? cfg.sttDeliveryRate()
                : (side == OrderSide.SELL ? cfg.sttIntradaySellRate() : BigDecimal.ZERO);
        BigDecimal stt = gross.multiply(sttRate).setScale(2, RoundingMode.HALF_UP);

        boolean isBse = "BSE".equalsIgnoreCase(exchange);
        BigDecimal exchRate = isBse ? cfg.exchangeTxnBseRate() : cfg.exchangeTxnNseRate();
        BigDecimal exchangeTxn = gross.multiply(exchRate).setScale(2, RoundingMode.HALF_UP);

        BigDecimal sebiFee = gross.multiply(cfg.sebiTurnoverRate()).setScale(2, RoundingMode.HALF_UP);

        BigDecimal stampRate = BigDecimal.ZERO;
        if (side == OrderSide.BUY) {
            stampRate = prod == ProductType.CNC ? cfg.stampDutyCncBuyRate() : cfg.stampDutyMisBuyRate();
        }
        BigDecimal stampDuty = gross.multiply(stampRate).setScale(2, RoundingMode.HALF_UP);

        BigDecimal taxableFees = brokerage.add(exchangeTxn).add(sebiFee);
        BigDecimal gst = taxableFees.multiply(cfg.gstRate()).setScale(2, RoundingMode.HALF_UP);

        BigDecimal dpCharge = (prod == ProductType.CNC && side == OrderSide.SELL)
                ? cfg.dpChargeCncSell().setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        BigDecimal totalCharges = brokerage.add(stt).add(exchangeTxn).add(sebiFee).add(stampDuty).add(gst).add(dpCharge)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal netAmount = side == OrderSide.BUY
                ? gross.add(totalCharges).setScale(2, RoundingMode.HALF_UP)
                : gross.subtract(totalCharges).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        return new ChargesBreakdown(brokerage, stt, exchangeTxn, sebiFee, stampDuty, gst, dpCharge,
                totalCharges, gross, netAmount);
    }
}

package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Effective-dated statutory fee, capital-gains tax rate, circuit band, and tick increment rule row. */
public record MarketRulesConfig(
        long id,
        String effectiveFrom,
        BigDecimal cncBrokerageRate,
        BigDecimal misBrokerageRate,
        BigDecimal misBrokerageCap,
        BigDecimal sttDeliveryRate,
        BigDecimal sttIntradaySellRate,
        BigDecimal exchangeTxnNseRate,
        BigDecimal exchangeTxnBseRate,
        BigDecimal sebiTurnoverRate,
        BigDecimal stampDutyCncBuyRate,
        BigDecimal stampDutyMisBuyRate,
        BigDecimal gstRate,
        BigDecimal dpChargeCncSell,
        BigDecimal stcgTaxRate,
        BigDecimal ltcgTaxRate,
        BigDecimal ltcgExemption,
        BigDecimal circuitLimitPct,
        BigDecimal tickSize
) {
    public static MarketRulesConfig defaults() {
        return new MarketRulesConfig(
                0L,
                "2020-01-01",
                BigDecimal.ZERO,
                new BigDecimal("0.0005"),
                new BigDecimal("20.00"),
                new BigDecimal("0.001"),
                new BigDecimal("0.00025"),
                new BigDecimal("0.0000297"),
                new BigDecimal("0.0000325"),
                new BigDecimal("0.000001"),
                new BigDecimal("0.00015"),
                new BigDecimal("0.00003"),
                new BigDecimal("0.18"),
                new BigDecimal("15.93"),
                new BigDecimal("0.20"),
                new BigDecimal("0.125"),
                new BigDecimal("125000.00"),
                new BigDecimal("0.20"),
                new BigDecimal("0.05")
        );
    }
}

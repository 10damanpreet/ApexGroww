package com.apexpulse.market.model;

import java.math.BigDecimal;

/** Itemized Indian equity statutory brokerage, taxes, and depository charges per trade. */
public record ChargesBreakdown(
        BigDecimal brokerage,
        BigDecimal stt,
        BigDecimal exchangeTxnFee,
        BigDecimal sebiFee,
        BigDecimal stampDuty,
        BigDecimal gst,
        BigDecimal dpCharge,
        BigDecimal totalCharges,
        BigDecimal grossAmount,
        BigDecimal netAmount
) {
    public static ChargesBreakdown zero(BigDecimal grossAmount) {
        BigDecimal g = grossAmount != null ? grossAmount : BigDecimal.ZERO;
        return new ChargesBreakdown(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, g, g
        );
    }
}

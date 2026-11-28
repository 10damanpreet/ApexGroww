package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.util.List;

/** Groww-style technical analysis summary: rating meter, moving averages, oscillators, and pivot levels. */
public record TechnicalIndicators(
        String symbol,
        String rating,
        int bullishCount,
        int neutralCount,
        int bearishCount,
        int scorePercent,
        double rsi14,
        String rsiSignal,
        double macd,
        double macdSignalLine,
        String macdSignal,
        BigDecimal pivotPoint,
        BigDecimal resistance1,
        BigDecimal resistance2,
        BigDecimal resistance3,
        BigDecimal support1,
        BigDecimal support2,
        BigDecimal support3,
        List<IndicatorSignal> movingAverages,
        List<IndicatorSignal> oscillators
) {
    public record IndicatorSignal(String name, String value, String action) {
    }
}

package com.apexpulse.market.engine;

import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.TechnicalIndicators;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Computes institutional-grade Groww technical indicators (Moving Averages, RSI, MACD,
 * Momentum, and Classic Pivot Support/Resistance levels) from real OHLCV candles.
 */
public class TechnicalAnalysisService {

    public TechnicalIndicators analyze(String symbol, BigDecimal currentPrice, List<PriceTick> rawTicks) {
        double price = currentPrice != null ? currentPrice.doubleValue() : 100.0;
        List<PriceTick> ticks = rawTicks != null ? rawTicks : List.of();
        double[] closes = extractCloses(ticks, price);

        double sma5 = sma(closes, 5);
        double sma10 = sma(closes, 10);
        double sma20 = sma(closes, 20);
        double sma50 = sma(closes, 50);
        double ema12 = ema(closes, 12);
        double ema26 = ema(closes, 26);
        double rsi14 = rsi(closes, 14);
        double[] macdVals = macd(closes);
        double macdVal = macdVals[0];
        double macdSig = macdVals[1];
        double momentum10 = closes.length > 10 ? closes[closes.length - 1] - closes[closes.length - 11] : 0.0;

        int bullish = 0;
        int bearish = 0;
        int neutral = 0;

        List<TechnicalIndicators.IndicatorSignal> maSignals = new ArrayList<>();
        double[][] maList = {
                {5, sma5}, {10, sma10}, {20, sma20}, {50, sma50}
        };
        for (double[] ma : maList) {
            int p = (int) ma[0];
            double val = ma[1];
            String action = price > val * 1.001 ? "Bullish" : (price < val * 0.999 ? "Bearish" : "Neutral");
            if ("Bullish".equals(action)) bullish++;
            else if ("Bearish".equals(action)) bearish++;
            else neutral++;
            maSignals.add(new TechnicalIndicators.IndicatorSignal("SMA (" + p + ")", format2(val), action));
        }

        String ema12Action = price > ema12 ? "Bullish" : "Bearish";
        if ("Bullish".equals(ema12Action)) bullish++; else bearish++;
        maSignals.add(new TechnicalIndicators.IndicatorSignal("EMA (12)", format2(ema12), ema12Action));

        String ema26Action = price > ema26 ? "Bullish" : "Bearish";
        if ("Bullish".equals(ema26Action)) bullish++; else bearish++;
        maSignals.add(new TechnicalIndicators.IndicatorSignal("EMA (26)", format2(ema26), ema26Action));

        String rsiAction = rsi14 >= 70 ? "Overbought" : (rsi14 <= 30 ? "Oversold" : (rsi14 >= 52 ? "Bullish" : (rsi14 <= 48 ? "Bearish" : "Neutral")));
        if ("Bullish".equals(rsiAction) || "Oversold".equals(rsiAction)) bullish++;
        else if ("Bearish".equals(rsiAction) || "Overbought".equals(rsiAction)) bearish++;
        else neutral++;

        String macdAction = macdVal > macdSig ? "Bullish" : (macdVal < macdSig ? "Bearish" : "Neutral");
        if ("Bullish".equals(macdAction)) bullish++;
        else if ("Bearish".equals(macdAction)) bearish++;
        else neutral++;

        String momAction = momentum10 > 0 ? "Bullish" : (momentum10 < 0 ? "Bearish" : "Neutral");
        if ("Bullish".equals(momAction)) bullish++;
        else if ("Bearish".equals(momAction)) bearish++;
        else neutral++;

        List<TechnicalIndicators.IndicatorSignal> oscSignals = List.of(
                new TechnicalIndicators.IndicatorSignal("RSI (14)", format2(rsi14), rsiAction),
                new TechnicalIndicators.IndicatorSignal("MACD (12,26)", format2(macdVal), macdAction),
                new TechnicalIndicators.IndicatorSignal("MACD Signal (9)", format2(macdSig), macdAction),
                new TechnicalIndicators.IndicatorSignal("Momentum (10)", format2(momentum10), momAction)
        );

        int total = Math.max(1, bullish + bearish + neutral);
        int scorePct = Math.round((bullish * 100f) / total);
        String rating;
        int net = bullish - bearish;
        if (net >= 5) rating = "Strongly Bullish";
        else if (net >= 2) rating = "Bullish";
        else if (net <= -5) rating = "Strongly Bearish";
        else if (net <= -2) rating = "Bearish";
        else rating = "Neutral";

        // Classic Pivot Point Support & Resistance from recent session bars
        double high = price * 1.015;
        double low = price * 0.985;
        double close = price;
        if (!ticks.isEmpty()) {
            int start = Math.max(0, ticks.size() - 20);
            high = Double.NEGATIVE_INFINITY;
            low = Double.POSITIVE_INFINITY;
            for (int i = start; i < ticks.size(); i++) {
                high = Math.max(high, ticks.get(i).high().doubleValue());
                low = Math.min(low, ticks.get(i).low().doubleValue());
            }
            close = ticks.get(ticks.size() - 1).close().doubleValue();
        }
        double pp = (high + low + close) / 3.0;
        double r1 = (2.0 * pp) - low;
        double s1 = (2.0 * pp) - high;
        double r2 = pp + (high - low);
        double s2 = pp - (high - low);
        double r3 = high + 2.0 * (pp - low);
        double s3 = low - 2.0 * (high - pp);

        return new TechnicalIndicators(
                symbol,
                rating,
                bullish,
                neutral,
                bearish,
                scorePct,
                round2(rsi14),
                rsiAction,
                round2(macdVal),
                round2(macdSig),
                macdAction,
                bd(pp),
                bd(r1),
                bd(r2),
                bd(r3),
                bd(Math.max(0.5, s1)),
                bd(Math.max(0.5, s2)),
                bd(Math.max(0.5, s3)),
                maSignals,
                oscSignals
        );
    }

    private static double[] extractCloses(List<PriceTick> ticks, double fallback) {
        if (ticks.isEmpty()) {
            return new double[]{fallback};
        }
        double[] arr = new double[ticks.size()];
        for (int i = 0; i < ticks.size(); i++) {
            arr[i] = ticks.get(i).close().doubleValue();
        }
        return arr;
    }

    private static double sma(double[] closes, int period) {
        int count = Math.min(period, closes.length);
        double sum = 0;
        for (int i = closes.length - count; i < closes.length; i++) {
            sum += closes[i];
        }
        return sum / count;
    }

    private static double ema(double[] closes, int period) {
        double k = 2.0 / (period + 1);
        double val = closes[0];
        for (int i = 1; i < closes.length; i++) {
            val = closes[i] * k + val * (1.0 - k);
        }
        return val;
    }

    private static double rsi(double[] closes, int period) {
        if (closes.length < 2) return 50.0;
        int len = Math.min(period, closes.length - 1);
        double gains = 0;
        double losses = 0;
        for (int i = closes.length - len; i < closes.length; i++) {
            double diff = closes[i] - closes[i - 1];
            if (diff > 0) gains += diff;
            else losses -= diff;
        }
        if (losses == 0) return gains == 0 ? 50.0 : 85.0;
        double rs = (gains / len) / (losses / len);
        return 100.0 - (100.0 / (1.0 + rs));
    }

    private static double[] macd(double[] closes) {
        if (closes.length < 2) return new double[]{0.0, 0.0};
        double[] macdSeries = new double[closes.length];
        double k12 = 2.0 / 13.0;
        double k26 = 2.0 / 27.0;
        double e12 = closes[0];
        double e26 = closes[0];
        for (int i = 0; i < closes.length; i++) {
            if (i > 0) {
                e12 = closes[i] * k12 + e12 * (1 - k12);
                e26 = closes[i] * k26 + e26 * (1 - k26);
            }
            macdSeries[i] = e12 - e26;
        }
        double signal = ema(macdSeries, 9);
        return new double[]{macdSeries[macdSeries.length - 1], signal};
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String format2(double v) {
        return String.format("%.2f", v);
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }
}

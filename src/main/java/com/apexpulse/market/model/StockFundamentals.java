package com.apexpulse.market.model;

/** Fundamental valuation ratios used by the stock screener and research panel. */
public record StockFundamentals(
        double peRatio,
        double roePercent,
        double dividendYieldPercent,
        double eps,
        double bookValue,
        double debtToEquity
) {
    public static StockFundamentals baselineForSector(String symbol, String sector, double currentPrice) {
        String s = sector == null ? "" : sector.toLowerCase();
        double pe;
        double roe;
        double div;
        double de;
        if (s.contains("tech")) {
            pe = 26.4; roe = 28.5; div = 2.15; de = 0.08;
        } else if (s.contains("bank") || s.contains("fin")) {
            pe = 18.2; roe = 16.4; div = 1.05; de = 1.40;
        } else if (s.contains("fmcg")) {
            pe = 42.0; roe = 29.0; div = 2.85; de = 0.05;
        } else if (s.contains("energy") || s.contains("oil")) {
            pe = 21.8; roe = 11.2; div = 0.65; de = 0.42;
        } else if (s.contains("auto")) {
            pe = 24.5; roe = 19.2; div = 1.15; de = 0.14;
        } else if (s.contains("health") || s.contains("pharma")) {
            pe = 33.4; roe = 18.0; div = 0.78; de = 0.19;
        } else if (s.contains("index")) {
            pe = 22.4; roe = 15.8; div = 1.25; de = 0.0;
        } else {
            pe = 27.0; roe = 16.5; div = 0.95; de = 0.35;
        }
        // Subtle deterministic per-symbol variation so screener sorting is realistic
        int hash = Math.abs(symbol != null ? symbol.hashCode() : 7);
        double peAdj = Math.round((pe + ((hash % 7) - 3) * 0.9) * 100.0) / 100.0;
        double roeAdj = Math.round((roe + ((hash % 5) - 2) * 0.8) * 100.0) / 100.0;
        double eps = peAdj > 0 ? Math.round((currentPrice / peAdj) * 100.0) / 100.0 : 10.0;
        double bv = roeAdj > 0 ? Math.round(((eps / (roeAdj / 100.0))) * 100.0) / 100.0 : currentPrice * 0.25;
        return new StockFundamentals(peAdj, roeAdj, div, eps, bv, de);
    }
}

package com.apexpulse.market.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Thread-safe equity entity using a ReentrantReadWriteLock to synchronize real-time
 * price updates (both real NSE/Yahoo live feeds and simulated ticks) and bounded OHLC history.
 */
public class Stock extends Asset {
    public static final int MAX_HISTORY_TICKS = 180;

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final Deque<PriceTick> priceHistory = new ArrayDeque<>(MAX_HISTORY_TICKS);

    private String currency;
    private String exchange;
    private BigDecimal dayOpen;
    private BigDecimal dayHigh;
    private BigDecimal dayLow;
    private BigDecimal fiftyTwoWeekHigh;
    private BigDecimal fiftyTwoWeekLow;
    private long volume;
    private final double volatility;
    private final double drift;
    private final double marketCapBillions;
    private Instant updatedAt;

    public Stock(
            String symbol,
            String companyName,
            String sector,
            BigDecimal currentPrice,
            BigDecimal previousClose,
            BigDecimal dayOpen,
            BigDecimal dayHigh,
            BigDecimal dayLow,
            long volume,
            double volatility,
            double drift,
            double marketCapBillions,
            Instant updatedAt
    ) {
        this(symbol, companyName, sector, inferCurrency(symbol), inferExchange(symbol),
                currentPrice, previousClose, dayOpen, dayHigh, dayLow,
                dayHigh.multiply(BigDecimal.valueOf(1.18)).setScale(2, RoundingMode.HALF_UP),
                dayLow.multiply(BigDecimal.valueOf(0.76)).max(BigDecimal.ONE).setScale(2, RoundingMode.HALF_UP),
                volume, volatility, drift, marketCapBillions, updatedAt);
    }

    public Stock(
            String symbol,
            String companyName,
            String sector,
            String currency,
            String exchange,
            BigDecimal currentPrice,
            BigDecimal previousClose,
            BigDecimal dayOpen,
            BigDecimal dayHigh,
            BigDecimal dayLow,
            BigDecimal fiftyTwoWeekHigh,
            BigDecimal fiftyTwoWeekLow,
            long volume,
            double volatility,
            double drift,
            double marketCapBillions,
            Instant updatedAt
    ) {
        super(symbol, companyName, sector, previousClose, currentPrice);
        this.currency = (currency == null || currency.isBlank()) ? inferCurrency(this.symbol) : currency.trim().toUpperCase();
        this.exchange = (exchange == null || exchange.isBlank()) ? inferExchange(this.symbol) : exchange.trim().toUpperCase();
        this.dayOpen = validatePositivePrice(dayOpen, "dayOpen");
        this.dayHigh = validatePositivePrice(dayHigh, "dayHigh");
        this.dayLow = validatePositivePrice(dayLow, "dayLow");
        this.fiftyTwoWeekHigh = fiftyTwoWeekHigh != null && fiftyTwoWeekHigh.compareTo(BigDecimal.ZERO) > 0
                ? fiftyTwoWeekHigh.setScale(2, RoundingMode.HALF_UP) : this.dayHigh;
        this.fiftyTwoWeekLow = fiftyTwoWeekLow != null && fiftyTwoWeekLow.compareTo(BigDecimal.ZERO) > 0
                ? fiftyTwoWeekLow.setScale(2, RoundingMode.HALF_UP) : this.dayLow;
        this.volume = Math.max(0L, volume);
        this.volatility = Math.max(0.001, volatility);
        this.drift = drift;
        this.marketCapBillions = Math.max(1.0, marketCapBillions);
        this.updatedAt = updatedAt != null ? updatedAt : Instant.now();
    }

    private static String inferCurrency(String symbol) {
        if (symbol != null && (symbol.endsWith(".NS") || symbol.endsWith(".BO"))) {
            return "INR";
        }
        return "USD";
    }

    private static String inferExchange(String symbol) {
        if (symbol != null && symbol.endsWith(".NS")) {
            return "NSE";
        }
        if (symbol != null && symbol.endsWith(".BO")) {
            return "BSE";
        }
        return "GLOBAL";
    }

    /** Applies a simulated market price tick and updates intraday OHLCV and bounded history. */
    public PriceTick applySimulatedTick(BigDecimal rawNewPrice, long deltaVolume, Instant timestamp) {
        BigDecimal nextClose = validatePositivePrice(rawNewPrice, "newPrice");
        Instant ts = timestamp != null ? timestamp : Instant.now();

        rwLock.writeLock().lock();
        try {
            BigDecimal tickOpen = this.currentPrice;
            BigDecimal spread = nextClose.multiply(BigDecimal.valueOf(0.0012)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal tickHigh = tickOpen.max(nextClose).add(spread);
            BigDecimal tickLow = tickOpen.min(nextClose).subtract(spread).max(BigDecimal.valueOf(0.50));

            this.currentPrice = nextClose;
            if (nextClose.compareTo(this.dayHigh) > 0) {
                this.dayHigh = nextClose;
            }
            if (nextClose.compareTo(this.dayLow) < 0) {
                this.dayLow = nextClose;
            }
            if (nextClose.compareTo(this.fiftyTwoWeekHigh) > 0) {
                this.fiftyTwoWeekHigh = nextClose;
            }
            if (nextClose.compareTo(this.fiftyTwoWeekLow) < 0) {
                this.fiftyTwoWeekLow = nextClose;
            }
            long addedVol = Math.max(10L, deltaVolume);
            this.volume += addedVol;
            this.updatedAt = ts;

            PriceTick tick = new PriceTick(ts, tickOpen, tickHigh, tickLow, nextClose, addedVol);
            if (priceHistory.size() >= MAX_HISTORY_TICKS) {
                priceHistory.pollFirst();
            }
            priceHistory.addLast(tick);
            return tick;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** Updates stock quote and intraday chart from a real-world market feed payload. */
    public void applyLiveMarketQuote(
            String currency,
            String exchange,
            BigDecimal livePrice,
            BigDecimal prevClose,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal w52High,
            BigDecimal w52Low,
            long volume,
            List<PriceTick> ticks,
            Instant timestamp
    ) {
        rwLock.writeLock().lock();
        try {
            if (currency != null && !currency.isBlank()) {
                this.currency = currency.trim().toUpperCase();
            }
            if (exchange != null && !exchange.isBlank()) {
                this.exchange = exchange.trim().toUpperCase();
            }
            if (livePrice != null && livePrice.compareTo(BigDecimal.ZERO) > 0) {
                this.currentPrice = livePrice.setScale(2, RoundingMode.HALF_UP);
            }
            if (prevClose != null && prevClose.compareTo(BigDecimal.ZERO) > 0) {
                this.previousClose = prevClose.setScale(2, RoundingMode.HALF_UP);
            }
            if (open != null && open.compareTo(BigDecimal.ZERO) > 0) {
                this.dayOpen = open.setScale(2, RoundingMode.HALF_UP);
            }
            if (high != null && high.compareTo(BigDecimal.ZERO) > 0) {
                this.dayHigh = high.setScale(2, RoundingMode.HALF_UP);
            }
            if (low != null && low.compareTo(BigDecimal.ZERO) > 0) {
                this.dayLow = low.setScale(2, RoundingMode.HALF_UP);
            }
            if (w52High != null && w52High.compareTo(BigDecimal.ZERO) > 0) {
                this.fiftyTwoWeekHigh = w52High.setScale(2, RoundingMode.HALF_UP);
            }
            if (w52Low != null && w52Low.compareTo(BigDecimal.ZERO) > 0) {
                this.fiftyTwoWeekLow = w52Low.setScale(2, RoundingMode.HALF_UP);
            }
            if (volume >= 0) {
                this.volume = volume;
            }
            this.updatedAt = timestamp != null ? timestamp : Instant.now();

            if (ticks != null && !ticks.isEmpty()) {
                priceHistory.clear();
                int start = Math.max(0, ticks.size() - MAX_HISTORY_TICKS);
                for (int i = start; i < ticks.size(); i++) {
                    priceHistory.addLast(ticks.get(i));
                }
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** Records trade execution volume without altering the market tick quote. */
    public void recordTradedVolume(long shares) {
        if (shares <= 0) {
            return;
        }
        rwLock.writeLock().lock();
        try {
            this.volume += shares;
            this.updatedAt = Instant.now();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** Seeds historical ticks on startup from persisted DB history or synthetic warm-up. */
    public void seedHistory(List<PriceTick> ticks) {
        if (ticks == null || ticks.isEmpty()) {
            return;
        }
        rwLock.writeLock().lock();
        try {
            priceHistory.clear();
            int start = Math.max(0, ticks.size() - MAX_HISTORY_TICKS);
            for (int i = start; i < ticks.size(); i++) {
                priceHistory.addLast(ticks.get(i));
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public BigDecimal getCurrentPrice() {
        rwLock.readLock().lock();
        try {
            return currentPrice;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public BigDecimal getCurrentBid() {
        rwLock.readLock().lock();
        try {
            BigDecimal halfSpread = currentPrice.multiply(BigDecimal.valueOf(0.0004))
                    .max(BigDecimal.valueOf(0.05))
                    .setScale(2, RoundingMode.HALF_UP);
            return currentPrice.subtract(halfSpread).max(BigDecimal.valueOf(0.01));
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public BigDecimal getCurrentAsk() {
        rwLock.readLock().lock();
        try {
            BigDecimal halfSpread = currentPrice.multiply(BigDecimal.valueOf(0.0004))
                    .max(BigDecimal.valueOf(0.05))
                    .setScale(2, RoundingMode.HALF_UP);
            return currentPrice.add(halfSpread);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public BigDecimal getPreviousClose() {
        rwLock.readLock().lock();
        try {
            return previousClose;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public String getCurrency() {
        return currency;
    }

    public String getExchange() {
        return exchange;
    }

    public double getVolatility() {
        return volatility;
    }

    public double getDrift() {
        return drift;
    }

    public double getMarketCapBillions() {
        return marketCapBillions;
    }

    public List<PriceTick> getPriceHistorySnapshot() {
        rwLock.readLock().lock();
        try {
            return List.copyOf(priceHistory);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public StockSnapshot snapshot() {
        rwLock.readLock().lock();
        try {
            BigDecimal price = this.currentPrice;
            BigDecimal prev = this.previousClose;
            BigDecimal changeAmt = price.subtract(prev).setScale(2, RoundingMode.HALF_UP);
            BigDecimal changePct = prev.compareTo(BigDecimal.ZERO) > 0
                    ? changeAmt.multiply(BigDecimal.valueOf(100)).divide(prev, 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

            BigDecimal halfSpread = price.multiply(BigDecimal.valueOf(0.0004))
                    .max(BigDecimal.valueOf(0.05))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal bid = price.subtract(halfSpread).max(BigDecimal.valueOf(0.01));
            BigDecimal ask = price.add(halfSpread);

            List<BigDecimal> sparkline = new ArrayList<>(Math.min(32, priceHistory.size()));
            int skip = Math.max(0, priceHistory.size() - 32);
            int idx = 0;
            for (PriceTick tick : priceHistory) {
                if (idx++ >= skip) {
                    sparkline.add(tick.close());
                }
            }
            if (sparkline.isEmpty()) {
                sparkline.add(price);
            }

            return new StockSnapshot(
                    symbol,
                    displayName,
                    sector,
                    currency,
                    exchange,
                    price,
                    prev,
                    dayOpen,
                    dayHigh,
                    dayLow,
                    fiftyTwoWeekHigh,
                    fiftyTwoWeekLow,
                    changeAmt,
                    changePct,
                    bid,
                    ask,
                    volume,
                    volatility,
                    drift,
                    marketCapBillions,
                    updatedAt,
                    List.copyOf(sparkline)
            );
        } finally {
            rwLock.readLock().unlock();
        }
    }
}

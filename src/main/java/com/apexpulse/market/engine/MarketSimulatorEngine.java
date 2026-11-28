package com.apexpulse.market.engine;

import com.apexpulse.market.db.MarketConfigDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.exception.FileStorageException;
import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.exception.StockNotFoundException;
import com.apexpulse.market.io.MarketDataProvider;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.io.ResilientMarketDataProvider;
import com.apexpulse.market.io.YahooFinanceFeedClient;
import com.apexpulse.market.model.MarketFeedMode;
import com.apexpulse.market.model.MarketIndexQuote;
import com.apexpulse.market.model.MarketNewsEvent;
import com.apexpulse.market.model.MarketSessionStatus;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.StockSearchResult;
import com.apexpulse.market.model.StockSnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Multithreaded market engine supporting BOTH:
 * 1) REAL_LIVE mode: pulls live NSE/BSE/Global quotes, indices (NIFTY 50, SENSEX), and 1D/1W/1M/1Y/5Y
 *    historical candles in parallel via YahooFinanceFeedClient; and
 * 2) SIMULATED mode: runs fast Geometric Brownian Motion ticks & news catalysts for after-hours/demo use.
 */
public class MarketSimulatorEngine implements AutoCloseable {
    public interface MarketListener {
        void onMarketTick(List<StockSnapshot> stocks, MarketNewsEvent newsEvent);
    }

    private record CachedRangeChart(List<PriceTick> ticks, Instant fetchedAt) {
        boolean isExpired(long ttlSeconds) {
            return Instant.now().isAfter(fetchedAt.plusSeconds(ttlSeconds));
        }
    }

    private record NewsTemplate(String template, double baseImpact) {
    }

    private static final List<NewsTemplate> NEWS_TEMPLATES = List.of(
            new NewsTemplate("Strong FII & domestic institutional buying lifts %s on heavy NSE volume", 0.024),
            new NewsTemplate("Quarterly EBITDA beat & margin upgrade boost sentiment in %s", 0.031),
            new NewsTemplate("Brokerages raise 12-month target price for %s following channel checks", 0.019),
            new NewsTemplate("Profit-taking near 52W highs weighs on %s intraday", -0.021),
            new NewsTemplate("Global macro & currency volatility triggers brief pullback in %s", -0.025),
            new NewsTemplate("Major order win & capex expansion announcement lifts %s", 0.029)
    );

    private final StockDao stockDao;
    private final MarketFileService fileService;
    private final YahooFinanceFeedClient liveFeedClient;
    private final ResilientMarketDataProvider resilientFeed;
    private final MarketDataProvider feedProvider;
    private final boolean liveRemoteEnabled;

    private final ConcurrentHashMap<String, Stock> stocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Stock> indexEntities = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MarketIndexQuote> indices = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedRangeChart> rangeChartCache = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<MarketListener> listeners = new CopyOnWriteArrayList<>();
    private final Deque<MarketNewsEvent> recentNews = new ArrayDeque<>(30);
    private final Object newsLock = new Object();

    private final ExecutorService liveFetchPool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "yahoo-live-fetcher");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "market-price-engine");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService dbSyncExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "market-db-checkpoint");
        t.setDaemon(true);
        return t;
    });

    private final AtomicReference<MarketFeedMode> feedMode;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean liveSyncInProgress = new AtomicBoolean(false);
    private final AtomicLong tickCounter = new AtomicLong(0);
    private final AtomicLong newsIdSeq = new AtomicLong(1);
    private final List<StockDao.SymbolTick> pendingTickBuffer = new ArrayList<>();
    private final Object bufferLock = new Object();

    private volatile long tickIntervalMs = 1500L;
    private volatile double volatilityMultiplier = 1.0;
    private volatile ScheduledFuture<?> tickTask;
    private volatile Consumer<List<String>> limitMatcherCallback;
    private volatile Consumer<List<StockSnapshot>> alertCheckCallback;
    private volatile Instant lastLiveRefreshAt = Instant.EPOCH;
    private volatile Instant sessionStart;
    private volatile Instant sessionEnd;
    private volatile Instant lastTradedAt = Instant.now();
    private volatile MarketConfigDao marketConfigDao;

    public MarketSimulatorEngine(StockDao stockDao, MarketFileService fileService)
            throws PersistenceException, FileStorageException {
        this(stockDao, fileService, false);
    }

    public MarketSimulatorEngine(StockDao stockDao, MarketFileService fileService, boolean liveRemoteEnabled)
            throws PersistenceException, FileStorageException {
        this.stockDao = stockDao;
        this.fileService = fileService;
        this.liveRemoteEnabled = liveRemoteEnabled;
        this.liveFeedClient = new YahooFinanceFeedClient();
        this.resilientFeed = new ResilientMarketDataProvider(List.of(this.liveFeedClient));
        this.feedProvider = this.resilientFeed;
        this.feedMode = new AtomicReference<>(liveRemoteEnabled ? MarketFeedMode.REAL_LIVE : MarketFeedMode.SIMULATED);
        seedDefaultIndices();
        bootstrapStocks();
    }

    private void seedDefaultIndices() {
        Instant now = Instant.now();
        seedIndexEntity("^NSEI", "NIFTY 50", "NSE", new BigDecimal("25680.00"), now);
        seedIndexEntity("^BSESN", "SENSEX", "BSE", new BigDecimal("83580.00"), now);
        seedIndexEntity("^NSEBANK", "NIFTY BANK", "NSE", new BigDecimal("63235.00"), now);
    }

    private void seedIndexEntity(String symbol, String name, String exchange, BigDecimal price, Instant now) {
        indices.put(symbol, new MarketIndexQuote(symbol, name, price, BigDecimal.ZERO, BigDecimal.ZERO, now));
        Stock idxStock = new Stock(
                symbol, name, "Index", "INR", exchange,
                price, price, price, price, price,
                price.multiply(BigDecimal.valueOf(1.12)), price.multiply(BigDecimal.valueOf(0.84)),
                0L, 0.009, 0.0001, 1000.0, now
        );
        idxStock.seedHistory(generateWarmupHistory(idxStock, 60));
        indexEntities.put(symbol, idxStock);
    }

    private void bootstrapStocks() throws PersistenceException, FileStorageException {
        List<Stock> dbStocks = stockDao.findAll();
        if (dbStocks.isEmpty()) {
            dbStocks = fileService.loadSeedStocks();
            List<StockSnapshot> initialSnapshots = dbStocks.stream().map(Stock::snapshot).toList();
            stockDao.upsertBatch(initialSnapshots);
        }

        List<StockDao.SymbolTick> warmupToPersist = new ArrayList<>();
        for (Stock stock : dbStocks) {
            List<PriceTick> existingHistory = stockDao.findRecentHistory(stock.getSymbol(), Stock.MAX_HISTORY_TICKS);
            if (existingHistory.size() < 30) {
                List<PriceTick> synthetic = generateWarmupHistory(stock, 60);
                stock.seedHistory(synthetic);
                for (PriceTick tick : synthetic) {
                    warmupToPersist.add(new StockDao.SymbolTick(stock.getSymbol(), tick));
                }
            } else {
                stock.seedHistory(existingHistory);
            }
            stocks.put(stock.getSymbol(), stock);
        }

        if (!warmupToPersist.isEmpty()) {
            stockDao.insertPriceTicksBatch(warmupToPersist);
        }

        if (liveRemoteEnabled) {
            refreshLiveMarketBatch();
        }
    }

    private static List<PriceTick> generateWarmupHistory(Stock stock, int count) {
        double targetClose = stock.getCurrentPrice().doubleValue();
        double sigma = Math.max(0.004, stock.getVolatility() * 0.45);
        double[] path = new double[count];
        path[count - 1] = targetClose;
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (int i = count - 2; i >= 0; i--) {
            double step = rng.nextGaussian() * sigma;
            path[i] = Math.max(2.0, path[i + 1] / Math.exp(step));
        }

        List<PriceTick> ticks = new ArrayList<>(count);
        Instant now = Instant.now();
        for (int i = 0; i < count; i++) {
            Instant ts = now.minus(count - 1L - i, ChronoUnit.MINUTES);
            BigDecimal open = BigDecimal.valueOf(i == 0 ? path[0] : path[i - 1]).setScale(2, RoundingMode.HALF_UP);
            BigDecimal close = BigDecimal.valueOf(path[i]).setScale(2, RoundingMode.HALF_UP);
            BigDecimal spread = close.multiply(BigDecimal.valueOf(0.002)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal high = open.max(close).add(spread);
            BigDecimal low = open.min(close).subtract(spread).max(BigDecimal.valueOf(0.50));
            long vol = 1500 + rng.nextLong(4500);
            ticks.add(new PriceTick(ts, open, high, low, close, vol));
        }
        return ticks;
    }

    public synchronized void start() {
        rescheduleTickLoop();
        dbSyncExecutor.scheduleAtFixedRate(this::flushCheckpointsSafe, 5, 5, TimeUnit.SECONDS);
    }

    public void setLimitMatcherCallback(Consumer<List<String>> callback) {
        this.limitMatcherCallback = callback;
    }

    public void setAlertCheckCallback(Consumer<List<StockSnapshot>> callback) {
        this.alertCheckCallback = callback;
    }

    public void setMarketConfigDao(MarketConfigDao dao) {
        this.marketConfigDao = dao;
    }

    public ResilientMarketDataProvider.ProviderHealth getDataProviderHealth() {
        return resilientFeed.getHealth();
    }

    public void addListener(MarketListener listener) {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(MarketListener listener) {
        listeners.remove(listener);
    }

    public synchronized void setRunning(boolean shouldRun) {
        this.running.set(shouldRun);
    }

    public boolean isRunning() {
        return running.get();
    }

    public MarketFeedMode getFeedMode() {
        return feedMode.get();
    }

    public MarketSessionStatus getExchangeSessionStatus() {
        java.time.ZoneId ist = java.time.ZoneId.of("Asia/Kolkata");
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter
                .ofPattern("dd MMM yyyy, hh:mm a 'IST'")
                .withZone(ist);

        if (feedMode.get() == MarketFeedMode.SIMULATED) {
            return new MarketSessionStatus(
                    true,
                    "SIMULATED 24x7",
                    "Simulated market open — instant ticks & execution enabled",
                    Instant.now(),
                    null,
                    null
            );
        }

        Instant now = Instant.now();
        java.time.LocalDate todayIst = now.atZone(ist).toLocalDate();
        String holidayDesc = marketConfigDao != null ? marketConfigDao.getHolidayDescription(todayIst) : null;
        boolean open;
        if (holidayDesc != null) {
            open = false;
        } else if (sessionStart != null && sessionEnd != null) {
            open = !now.isBefore(sessionStart) && now.isBefore(sessionEnd);
        } else {
            java.time.ZonedDateTime zdt = now.atZone(ist);
            java.time.DayOfWeek dow = zdt.getDayOfWeek();
            boolean weekday = dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY;
            java.time.LocalTime lt = zdt.toLocalTime();
            open = weekday && !lt.isBefore(java.time.LocalTime.of(9, 15)) && lt.isBefore(java.time.LocalTime.of(15, 30));
        }

        Instant lastTs = lastTradedAt != null ? lastTradedAt : now;
        String lastFormatted = fmt.format(lastTs);
        if (holidayDesc != null) {
            return new MarketSessionStatus(
                    false,
                    "NSE HOLIDAY",
                    "Market Holiday (" + holidayDesc + ") · Last traded " + lastFormatted + " · AMO orders queued",
                    lastTs,
                    sessionStart,
                    sessionEnd
            );
        }
        if (open) {
            return new MarketSessionStatus(
                    true,
                    "NSE LIVE",
                    "NSE Open (09:15 AM – 03:30 PM IST) · Last traded " + lastFormatted,
                    lastTs,
                    sessionStart,
                    sessionEnd
            );
        }
        return new MarketSessionStatus(
                false,
                "NSE CLOSED",
                "Market closed · Last traded price as of " + lastFormatted + " · Advance (AMO) orders enabled",
                lastTs,
                sessionStart,
                sessionEnd
        );
    }

    public synchronized void setFeedMode(MarketFeedMode mode) {
        if (mode != null) {
            this.feedMode.set(mode);
            if (mode == MarketFeedMode.REAL_LIVE && liveRemoteEnabled) {
                liveFetchPool.submit(this::refreshLiveMarketBatch);
            } else if (mode == MarketFeedMode.SIMULATED) {
                scheduler.execute(() -> stepMarketTick(null));
            }
        }
    }

    public synchronized void setTickIntervalMs(long intervalMs) {
        long clamped = Math.max(400L, Math.min(intervalMs, 10000L));
        if (clamped != this.tickIntervalMs) {
            this.tickIntervalMs = clamped;
            rescheduleTickLoop();
        }
    }

    public long getTickIntervalMs() {
        return tickIntervalMs;
    }

    public void setVolatilityMultiplier(double multiplier) {
        this.volatilityMultiplier = Math.max(0.25, Math.min(multiplier, 4.0));
    }

    public double getVolatilityMultiplier() {
        return volatilityMultiplier;
    }

    public long getTickCounter() {
        return tickCounter.get();
    }

    private void rescheduleTickLoop() {
        if (tickTask != null) {
            tickTask.cancel(false);
        }
        tickTask = scheduler.scheduleAtFixedRate(
                this::executeLoopSafely,
                tickIntervalMs,
                tickIntervalMs,
                TimeUnit.MILLISECONDS
        );
    }

    private void executeLoopSafely() {
        try {
            if (!running.get()) {
                return;
            }
            if (feedMode.get() == MarketFeedMode.REAL_LIVE && liveRemoteEnabled) {
                // Poll real Yahoo quotes every 5 seconds; emit SSE heartbeat/live snapshots
                if (Instant.now().isAfter(lastLiveRefreshAt.plusSeconds(5))) {
                    refreshLiveMarketBatch();
                } else {
                    tickCounter.incrementAndGet();
                    broadcastSnapshots(null);
                }
            } else {
                stepMarketTick(null);
            }
        } catch (Exception ex) {
            System.err.println("[MarketSimulatorEngine] Loop error: " + ex.getMessage());
        }
    }

    /** Pulls live NSE/Global quotes and benchmark indices in parallel via YahooFinanceFeedClient. */
    public void refreshLiveMarketBatch() {
        if (!liveSyncInProgress.compareAndSet(false, true)) {
            return;
        }
        try {
            List<CompletableFuture<Void>> tasks = new ArrayList<>();

            // Refresh indices in parallel (both summary strip and full chart/ohlc index entity)
            refreshSingleIndexAsync(tasks, "^NSEI", "NIFTY 50", "NSE");
            refreshSingleIndexAsync(tasks, "^BSESN", "SENSEX", "BSE");
            refreshSingleIndexAsync(tasks, "^NSEBANK", "NIFTY BANK", "NSE");

            // Refresh tracked stocks in parallel
            List<String> updatedSymbols = new CopyOnWriteArrayList<>();
            for (Stock stock : stocks.values()) {
                tasks.add(CompletableFuture.runAsync(() -> {
                    Optional<YahooFinanceFeedClient.LiveChartData> liveOpt =
                            feedProvider.fetchChart(stock.getSymbol(), "1D");
                    liveOpt.ifPresent(data -> {
                        stock.applyLiveMarketQuote(
                                data.currency(),
                                data.exchange(),
                                data.currentPrice(),
                                data.previousClose(),
                                data.dayOpen(),
                                data.dayHigh(),
                                data.dayLow(),
                                data.fiftyTwoWeekHigh(),
                                data.fiftyTwoWeekLow(),
                                data.volume(),
                                data.ticks(),
                                data.updatedAt()
                        );
                        if (data.sessionStart() != null) {
                            this.sessionStart = data.sessionStart();
                        }
                        if (data.sessionEnd() != null) {
                            this.sessionEnd = data.sessionEnd();
                        }
                        if (data.updatedAt() != null) {
                            this.lastTradedAt = data.updatedAt();
                        }
                        updatedSymbols.add(stock.getSymbol());
                    });
                }, liveFetchPool));
            }

            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0]))
                    .orTimeout(8, TimeUnit.SECONDS)
                    .exceptionally(ex -> null)
                    .join();

            lastLiveRefreshAt = Instant.now();
            tickCounter.incrementAndGet();

            if (!updatedSymbols.isEmpty()) {
                List<StockSnapshot> allSnaps = getAllSnapshots();
                stockDao.upsertBatch(allSnaps);
                if (limitMatcherCallback != null) {
                    limitMatcherCallback.accept(updatedSymbols);
                }
                if (alertCheckCallback != null) {
                    try {
                        alertCheckCallback.accept(allSnaps);
                    } catch (Exception ignored) {
                    }
                }
            }
            broadcastSnapshots(null);
        } catch (Exception ex) {
            System.err.println("[MarketSimulatorEngine] Live feed refresh error: " + ex.getMessage());
        } finally {
            liveSyncInProgress.set(false);
        }
    }

    /** Searches live global/NSE equities and local watchlist. */
    public List<StockSearchResult> searchStocks(String query) {
        String clean = query == null ? "" : query.trim();
        Set<String> localKeys = new HashSet<>(stocks.keySet());
        if (clean.isEmpty()) {
            return stocks.values().stream()
                    .sorted(Comparator.comparing(Stock::getSymbol))
                    .limit(10)
                    .map(s -> new StockSearchResult(
                            s.getSymbol(), s.getDisplayName(), s.getDisplayName(),
                            s.getExchange(), s.getSector(), true))
                    .toList();
        }

        List<StockSearchResult> localMatches = stocks.values().stream()
                .filter(s -> s.getSymbol().toLowerCase().contains(clean.toLowerCase())
                        || s.getDisplayName().toLowerCase().contains(clean.toLowerCase()))
                .map(s -> new StockSearchResult(
                        s.getSymbol(), s.getDisplayName(), s.getDisplayName(),
                        s.getExchange(), s.getSector(), true))
                .toList();

        if (!liveRemoteEnabled) {
            return localMatches;
        }

        List<StockSearchResult> remote = feedProvider.searchEquities(clean, localKeys);
        if (remote.isEmpty()) {
            return localMatches;
        }
        return remote;
    }

    /** Tracks any searched stock into the live registry & H2 database so it can be charted and traded. */
    public StockSnapshot trackOrLoadStock(String rawSymbol) throws StockNotFoundException, PersistenceException {
        String normalized = Stock.normalizeSymbol(rawSymbol);
        Stock existing = stocks.get(normalized);
        if (existing != null) {
            return existing.snapshot();
        }
        if (!liveRemoteEnabled) {
            throw new StockNotFoundException(normalized);
        }
        YahooFinanceFeedClient.LiveChartData data = feedProvider.fetchChart(normalized, "1D")
                .orElseThrow(() -> new StockNotFoundException(normalized));

        Stock created = new Stock(
                data.symbol(),
                data.companyName(),
                data.sector(),
                data.currency(),
                data.exchange(),
                data.currentPrice(),
                data.previousClose(),
                data.dayOpen(),
                data.dayHigh(),
                data.dayLow(),
                data.fiftyTwoWeekHigh(),
                data.fiftyTwoWeekLow(),
                data.volume(),
                0.015,
                0.0002,
                500.0,
                data.updatedAt()
        );
        if (!data.ticks().isEmpty()) {
            created.seedHistory(data.ticks());
        } else {
            created.seedHistory(generateWarmupHistory(created, 45));
        }

        stocks.put(created.getSymbol(), created);
        StockSnapshot snap = created.snapshot();
        stockDao.upsertStock(snap);
        return snap;
    }

    /** Returns real-world OHLCV candles for 1D, 1W, 1M, 1Y, or 5Y timeframes (including live trailing tick in SIMULATED mode). */
    public List<PriceTick> getChartHistory(String symbol, String uiRange) throws StockNotFoundException {
        Stock stock = getStock(symbol);
        String range = (uiRange == null || uiRange.isBlank()) ? "1D" : uiRange.trim().toUpperCase();
        if ("1D".equals(range)) {
            List<PriceTick> local = stock.getPriceHistorySnapshot();
            if (!local.isEmpty()) {
                return local;
            }
        }
        if (liveRemoteEnabled) {
            String cacheKey = stock.getSymbol() + "::" + range;
            long ttl = "1D".equals(range) ? 15L : 180L;
            CachedRangeChart cached = rangeChartCache.get(cacheKey);
            List<PriceTick> ticks = null;
            if (cached != null && !cached.isExpired(ttl)) {
                ticks = cached.ticks();
            } else {
                Optional<YahooFinanceFeedClient.LiveChartData> live = feedProvider.fetchChart(stock.getSymbol(), range);
                if (live.isPresent() && !live.get().ticks().isEmpty()) {
                    ticks = live.get().ticks();
                    rangeChartCache.put(cacheKey, new CachedRangeChart(ticks, Instant.now()));
                }
            }
            if (ticks != null && !ticks.isEmpty()) {
                if (feedMode.get() == MarketFeedMode.SIMULATED && !"1D".equals(range)) {
                    return appendLiveSimulatedCandle(ticks, stock);
                }
                return ticks;
            }
        }
        if (!"1D".equals(range)) {
            return synthesizeRangeHistory(stock, range);
        }
        return stock.getPriceHistorySnapshot();
    }

    private static List<PriceTick> appendLiveSimulatedCandle(List<PriceTick> baseTicks, Stock stock) {
        List<PriceTick> out = new ArrayList<>(baseTicks);
        PriceTick last = out.get(out.size() - 1);
        StockSnapshot snap = stock.snapshot();
        BigDecimal liveClose = snap.currentPrice();
        Instant nowTs = snap.updatedAt() != null ? snap.updatedAt() : Instant.now();
        if (!nowTs.isAfter(last.timestamp())) {
            nowTs = last.timestamp().plusSeconds(1);
        }
        BigDecimal open = last.close();
        BigDecimal high = open.max(liveClose).max(snap.dayHigh());
        BigDecimal low = open.min(liveClose).min(snap.dayLow());
        out.add(new PriceTick(nowTs, open, high, low, liveClose, Math.max(1000L, snap.volume())));
        return out;
    }

    private static List<PriceTick> synthesizeRangeHistory(Stock stock, String range) {
        int points;
        long stepMinutes;
        double stepSigma;
        switch (range) {
            case "1W", "5D" -> { points = 35; stepMinutes = 60L * 4; stepSigma = 0.008; }
            case "1M", "1MO" -> { points = 30; stepMinutes = 60L * 24; stepSigma = 0.015; }
            case "1Y" -> { points = 52; stepMinutes = 60L * 24 * 7; stepSigma = 0.032; }
            case "5Y", "ALL" -> { points = 60; stepMinutes = 60L * 24 * 30; stepSigma = 0.055; }
            default -> { points = 40; stepMinutes = 5L; stepSigma = 0.004; }
        }
        StockSnapshot snap = stock.snapshot();
        double targetClose = snap.currentPrice().doubleValue();
        double[] path = new double[points];
        path[points - 1] = targetClose;
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (int i = points - 2; i >= 0; i--) {
            double step = (stock.getDrift() * 2.0) + rng.nextGaussian() * stepSigma;
            path[i] = Math.max(2.0, path[i + 1] / Math.exp(step));
        }
        List<PriceTick> ticks = new ArrayList<>(points);
        Instant end = snap.updatedAt() != null ? snap.updatedAt() : Instant.now();
        for (int i = 0; i < points; i++) {
            Instant ts = end.minus((points - 1L - i) * stepMinutes, ChronoUnit.MINUTES);
            BigDecimal open = BigDecimal.valueOf(i == 0 ? path[0] : path[i - 1]).setScale(2, RoundingMode.HALF_UP);
            BigDecimal close = BigDecimal.valueOf(path[i]).setScale(2, RoundingMode.HALF_UP);
            BigDecimal spread = close.multiply(BigDecimal.valueOf(0.006)).setScale(2, RoundingMode.HALF_UP);
            ticks.add(new PriceTick(ts, open, open.max(close).add(spread),
                    open.min(close).subtract(spread).max(BigDecimal.ONE), close, 12_000L + rng.nextLong(25_000L)));
        }
        return ticks;
    }

    /** Advances all stocks by one simulated tick (used in SIMULATED mode, step mode, and unit tests). */
    public List<StockSnapshot> stepMarketTick(MarketNewsEvent explicitNews) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double marketFactor = rng.nextGaussian() * 0.0018 * volatilityMultiplier;
        Map<String, Double> sectorFactors = new HashMap<>();
        Instant now = Instant.now();

        MarketNewsEvent news = explicitNews;
        long currentTick = tickCounter.incrementAndGet();
        if (news == null && currentTick % 18 == 0 && !stocks.isEmpty()) {
            news = createRandomNewsEvent(null);
        }
        if (news != null) {
            synchronized (newsLock) {
                if (recentNews.size() >= 30) {
                    recentNews.pollFirst();
                }
                recentNews.addLast(news);
            }
        }

        List<StockSnapshot> snapshots = new ArrayList<>(stocks.size());
        List<StockDao.SymbolTick> tickBatch = new ArrayList<>(stocks.size());
        List<String> updatedSymbols = new ArrayList<>(stocks.size());

        for (Stock stock : stocks.values()) {
            double sectorShock = sectorFactors.computeIfAbsent(
                    stock.getSector(),
                    s -> rng.nextGaussian() * 0.0022 * volatilityMultiplier
            );
            double sigma = stock.getVolatility() * 0.25 * volatilityMultiplier;
            double idiosyncratic = rng.nextGaussian() * sigma;
            double newsShock = 0.0;
            if (news != null) {
                if (stock.getSymbol().equals(news.symbol())) {
                    newsShock = news.impactPercent() / 100.0;
                } else if (stock.getSector().equalsIgnoreCase(news.sector())) {
                    newsShock = (news.impactPercent() / 100.0) * 0.28;
                }
            }

            double logReturn = (stock.getDrift() * 0.05) + marketFactor + sectorShock + idiosyncratic + newsShock;
            logReturn = Math.max(-0.06, Math.min(0.06, logReturn));

            double current = stock.getCurrentPrice().doubleValue();
            double next = Math.max(1.00, current * Math.exp(logReturn));
            BigDecimal nextPrice = BigDecimal.valueOf(next).setScale(2, RoundingMode.HALF_UP);

            long deltaVol = Math.round(400 + Math.abs(logReturn) * 280_000 + rng.nextInt(900));
            PriceTick tick = stock.applySimulatedTick(nextPrice, deltaVol, now);

            snapshots.add(stock.snapshot());
            tickBatch.add(new StockDao.SymbolTick(stock.getSymbol(), tick));
            updatedSymbols.add(stock.getSymbol());
        }

        snapshots.sort(Comparator.comparing(StockSnapshot::symbol));

        // Step benchmark index entities too so NIFTY 50 / SENSEX / NIFTY BANK stay live in SIMULATED mode
        for (Map.Entry<String, Stock> entry : indexEntities.entrySet()) {
            Stock idxStock = entry.getValue();
            double idxReturn = (marketFactor * 0.65) + rng.nextGaussian() * (idxStock.getVolatility() * 0.22 * volatilityMultiplier);
            double nextIdxPrice = Math.max(100.0, idxStock.getCurrentPrice().doubleValue() * Math.exp(Math.max(-0.03, Math.min(0.03, idxReturn))));
            idxStock.applySimulatedTick(BigDecimal.valueOf(nextIdxPrice).setScale(2, RoundingMode.HALF_UP), 0L, now);
            StockSnapshot idxSnap = idxStock.snapshot();
            MarketIndexQuote prevQuote = indices.get(entry.getKey());
            String idxName = prevQuote != null ? prevQuote.name() : idxStock.getDisplayName();
            indices.put(entry.getKey(), new MarketIndexQuote(
                    entry.getKey(), idxName, idxSnap.currentPrice(), idxSnap.changeAmount(), idxSnap.changePercent(), now));
        }

        synchronized (bufferLock) {
            pendingTickBuffer.addAll(tickBatch);
        }

        if (limitMatcherCallback != null) {
            try {
                limitMatcherCallback.accept(updatedSymbols);
            } catch (Exception ex) {
                System.err.println("[MarketSimulatorEngine] Limit matcher error: " + ex.getMessage());
            }
        }
        if (alertCheckCallback != null) {
            try {
                alertCheckCallback.accept(snapshots);
            } catch (Exception ignored) {
            }
        }

        broadcastSnapshots(snapshots, news);
        return snapshots;
    }

    private void broadcastSnapshots(MarketNewsEvent news) {
        broadcastSnapshots(getAllSnapshots(), news);
    }

    private void broadcastSnapshots(List<StockSnapshot> snapshots, MarketNewsEvent news) {
        for (MarketListener listener : listeners) {
            try {
                listener.onMarketTick(snapshots, news);
            } catch (Exception ignored) {
            }
        }
    }

    public MarketNewsEvent triggerNewsShock(String optionalSymbol) throws StockNotFoundException {
        Stock target;
        if (optionalSymbol != null && !optionalSymbol.isBlank()) {
            target = getStock(optionalSymbol);
        } else {
            List<Stock> list = new ArrayList<>(stocks.values());
            if (list.isEmpty()) {
                throw new StockNotFoundException("NONE");
            }
            target = list.get(ThreadLocalRandom.current().nextInt(list.size()));
        }
        MarketNewsEvent event = createRandomNewsEvent(target);
        stepMarketTick(event);
        return event;
    }

    private MarketNewsEvent createRandomNewsEvent(Stock explicitTarget) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        Stock target = explicitTarget;
        if (target == null) {
            List<Stock> list = new ArrayList<>(stocks.values());
            target = list.get(rng.nextInt(list.size()));
        }
        NewsTemplate tmpl = NEWS_TEMPLATES.get(rng.nextInt(NEWS_TEMPLATES.size()));
        double jitter = 0.75 + rng.nextDouble() * 0.65;
        double impactPct = Math.round(tmpl.baseImpact() * jitter * 10000.0) / 100.0;
        String headline = String.format(tmpl.template(), target.getSymbol() + " (" + target.getDisplayName() + ")");
        return new MarketNewsEvent(
                newsIdSeq.getAndIncrement(),
                headline,
                target.getSector(),
                target.getSymbol(),
                impactPct,
                Instant.now()
        );
    }

    private void refreshSingleIndexAsync(List<CompletableFuture<Void>> tasks, String symbol, String name, String exch) {
        tasks.add(CompletableFuture.runAsync(() -> {
            feedProvider.fetchChart(symbol, "1D").ifPresent(data -> {
                Stock idxEntity = indexEntities.get(symbol);
                if (idxEntity != null) {
                    idxEntity.applyLiveMarketQuote(
                            "INR", exch, data.currentPrice(), data.previousClose(),
                            data.dayOpen(), data.dayHigh(), data.dayLow(),
                            data.fiftyTwoWeekHigh(), data.fiftyTwoWeekLow(),
                            data.volume(), data.ticks(), data.updatedAt()
                    );
                }
                BigDecimal change = data.currentPrice().subtract(data.previousClose()).setScale(2, RoundingMode.HALF_UP);
                BigDecimal pct = data.previousClose().compareTo(BigDecimal.ZERO) > 0
                        ? change.multiply(BigDecimal.valueOf(100)).divide(data.previousClose(), 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                indices.put(symbol, new MarketIndexQuote(symbol, name, data.currentPrice(), change, pct, data.updatedAt()));
            });
        }, liveFetchPool));
    }

    public Stock getStock(String symbol) throws StockNotFoundException {
        if (symbol == null || symbol.isBlank()) {
            throw new StockNotFoundException(String.valueOf(symbol));
        }
        String normalized = Stock.normalizeSymbol(symbol);
        Stock stock = stocks.get(normalized);
        if (stock == null) {
            stock = indexEntities.get(normalized);
        }
        if (stock == null) {
            throw new StockNotFoundException(normalized);
        }
        return stock;
    }

    public List<StockSnapshot> getAllSnapshots() {
        return stocks.values().stream()
                .map(Stock::snapshot)
                .sorted(Comparator.comparing(StockSnapshot::symbol))
                .toList();
    }

    public List<MarketIndexQuote> getMarketIndices() {
        return List.of("^NSEI", "^BSESN", "^NSEBANK").stream()
                .map(indices::get)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    public record SectorPerformance(
            String sector,
            int stockCount,
            double avgChangePercent,
            int advancers,
            int decliners,
            String topSymbol
    ) {
    }

    public record MarketOverview(
            List<StockSnapshot> topGainers,
            List<StockSnapshot> topLosers,
            List<StockSnapshot> near52WeekHighs,
            List<StockSnapshot> near52WeekLows,
            List<SectorPerformance> sectorHeatmap,
            ResilientMarketDataProvider.ProviderHealth dataHealth
    ) {
    }

    /** Builds NSE/BSE Market Overview (top gainers/losers, 52W extremes, and sector heatmap). */
    public MarketOverview getMarketOverview() {
        List<StockSnapshot> all = getAllSnapshots();
        List<StockSnapshot> gainers = all.stream()
                .sorted(Comparator.comparing(StockSnapshot::changePercent).reversed())
                .limit(6)
                .toList();
        List<StockSnapshot> losers = all.stream()
                .sorted(Comparator.comparing(StockSnapshot::changePercent))
                .limit(6)
                .toList();
        List<StockSnapshot> nearHighs = all.stream()
                .filter(s -> s.fiftyTwoWeekHigh().compareTo(BigDecimal.ZERO) > 0)
                .sorted(Comparator.comparingDouble(s ->
                        s.fiftyTwoWeekHigh().subtract(s.currentPrice()).doubleValue() / s.fiftyTwoWeekHigh().doubleValue()))
                .limit(5)
                .toList();
        List<StockSnapshot> nearLows = all.stream()
                .filter(s -> s.fiftyTwoWeekLow().compareTo(BigDecimal.ZERO) > 0)
                .sorted(Comparator.comparingDouble(s ->
                        s.currentPrice().subtract(s.fiftyTwoWeekLow()).doubleValue() / s.fiftyTwoWeekLow().doubleValue()))
                .limit(5)
                .toList();

        Map<String, List<StockSnapshot>> bySector = new HashMap<>();
        for (StockSnapshot s : all) {
            bySector.computeIfAbsent(s.sector(), k -> new ArrayList<>()).add(s);
        }
        List<SectorPerformance> heatmap = bySector.entrySet().stream()
                .map(e -> {
                    List<StockSnapshot> items = e.getValue();
                    double avg = items.stream().mapToDouble(x -> x.changePercent().doubleValue()).average().orElse(0.0);
                    int adv = (int) items.stream().filter(x -> x.changePercent().doubleValue() > 0).count();
                    int dec = (int) items.stream().filter(x -> x.changePercent().doubleValue() < 0).count();
                    String top = items.stream()
                            .max(Comparator.comparing(StockSnapshot::changePercent))
                            .map(StockSnapshot::symbol)
                            .orElse("");
                    return new SectorPerformance(e.getKey(), items.size(), Math.round(avg * 100.0) / 100.0, adv, dec, top);
                })
                .sorted(Comparator.comparingDouble(SectorPerformance::avgChangePercent).reversed())
                .toList();

        return new MarketOverview(gainers, losers, nearHighs, nearLows, heatmap, getDataProviderHealth());
    }

    /** Screens live market stocks by sector and fundamental ratios (PE, ROE, Dividend Yield). */
    public List<StockSnapshot> screenStocks(String sector, Double maxPe, Double minRoe, Double minDivYield, String sortBy) {
        return stocks.values().stream()
                .map(Stock::snapshot)
                .filter(s -> sector == null || sector.isBlank() || "ALL".equalsIgnoreCase(sector.trim())
                        || s.sector().equalsIgnoreCase(sector.trim()))
                .filter(s -> maxPe == null || s.fundamentals().peRatio() <= maxPe)
                .filter(s -> minRoe == null || s.fundamentals().roePercent() >= minRoe)
                .filter(s -> minDivYield == null || s.fundamentals().dividendYieldPercent() >= minDivYield)
                .sorted(screenerComparator(sortBy))
                .toList();
    }

    private static Comparator<StockSnapshot> screenerComparator(String sortBy) {
        if (sortBy == null) return Comparator.comparing(StockSnapshot::symbol);
        return switch (sortBy.trim().toLowerCase()) {
            case "pe_asc" -> Comparator.comparingDouble(s -> s.fundamentals().peRatio());
            case "roe_desc" -> Comparator.comparingDouble((StockSnapshot s) -> s.fundamentals().roePercent()).reversed();
            case "div_desc" -> Comparator.comparingDouble((StockSnapshot s) -> s.fundamentals().dividendYieldPercent()).reversed();
            case "gainers" -> Comparator.comparing(StockSnapshot::changePercent).reversed();
            case "losers" -> Comparator.comparing(StockSnapshot::changePercent);
            case "mcap_desc" -> Comparator.comparingDouble(StockSnapshot::marketCapBillions).reversed();
            default -> Comparator.comparing(StockSnapshot::symbol);
        };
    }

    public List<MarketNewsEvent> getRecentNews() {
        synchronized (newsLock) {
            List<MarketNewsEvent> list = new ArrayList<>(recentNews);
            java.util.Collections.reverse(list);
            return list;
        }
    }

    public List<StockSnapshot> importStocksFromCsv(String csvContent)
            throws FileStorageException, PersistenceException {
        List<Stock> imported = fileService.parseStocksCsv(csvContent);
        List<StockSnapshot> snaps = new ArrayList<>(imported.size());
        List<StockDao.SymbolTick> ticks = new ArrayList<>();
        for (Stock s : imported) {
            List<PriceTick> warmup = generateWarmupHistory(s, 45);
            s.seedHistory(warmup);
            stocks.put(s.getSymbol(), s);
            snaps.add(s.snapshot());
            for (PriceTick t : warmup) {
                ticks.add(new StockDao.SymbolTick(s.getSymbol(), t));
            }
        }
        stockDao.upsertBatch(snaps);
        stockDao.insertPriceTicksBatch(ticks);
        return snaps;
    }

    private void flushCheckpointsSafe() {
        try {
            flushCheckpoints();
        } catch (Exception ex) {
            System.err.println("[MarketSimulatorEngine] Checkpoint error: " + ex.getMessage());
        }
    }

    public void flushCheckpoints() throws PersistenceException {
        List<StockDao.SymbolTick> ticksToSave;
        synchronized (bufferLock) {
            if (pendingTickBuffer.isEmpty()) {
                return;
            }
            ticksToSave = new ArrayList<>(pendingTickBuffer);
            pendingTickBuffer.clear();
        }
        stockDao.upsertBatch(getAllSnapshots());
        stockDao.insertPriceTicksBatch(ticksToSave);
    }

    @Override
    public void close() {
        running.set(false);
        scheduler.shutdownNow();
        liveFetchPool.shutdownNow();
        dbSyncExecutor.shutdown();
        try {
            flushCheckpoints();
            dbSyncExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }
}

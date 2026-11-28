package com.apexpulse.market.engine;

import com.apexpulse.market.exception.InvalidOrderException;
import com.apexpulse.market.exception.MarketException;
import com.apexpulse.market.model.ConcurrencyReport;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.PortfolioPosition;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.TransactionRecord;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Executes high-contention simultaneous trading stress tests using a thread pool
 * and CountDownLatch barrier, then mathematically reconciles JDBC balances and holdings.
 */
public class ConcurrencyStressService {
    private final TradingService tradingService;
    private final MarketSimulatorEngine market;

    public ConcurrencyStressService(TradingService tradingService, MarketSimulatorEngine market) {
        this.tradingService = tradingService;
        this.market = market;
    }

    public ConcurrencyReport runStressTest(long userId, int threadCount, int ordersPerThread, List<String> targetSymbols)
            throws MarketException {
        if (threadCount < 2 || threadCount > 48) {
            throw new InvalidOrderException("threadCount must be between 2 and 48");
        }
        if (ordersPerThread < 1 || ordersPerThread > 50) {
            throw new InvalidOrderException("ordersPerThread must be between 1 and 50");
        }

        List<String> symbols = (targetSymbols == null || targetSymbols.isEmpty())
                ? market.getAllSnapshots().stream().limit(4).map(StockSnapshot::symbol).toList()
                : targetSymbols.stream().map(s -> s.trim().toUpperCase()).toList();
        if (symbols.isEmpty()) {
            throw new InvalidOrderException("No tradable symbols available for concurrency stress test");
        }

        PortfolioSummary before = tradingService.getPortfolioSummary(userId);
        BigDecimal initialCash = before.cashBalance();

        AtomicInteger filled = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);
        List<TransactionRecord> filledRecords = Collections.synchronizedList(new ArrayList<>());
        List<String> traces = Collections.synchronizedList(new ArrayList<>());

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount, new ThreadFactoryWithPrefix("stress-bot-"));
        long startNanos = System.nanoTime();

        try {
            List<Future<?>> futures = new ArrayList<>(threadCount);
            for (int t = 0; t < threadCount; t++) {
                final int workerIndex = t;
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                        ThreadLocalRandom rng = ThreadLocalRandom.current();
                        for (int i = 0; i < ordersPerThread; i++) {
                            String sym = symbols.get(rng.nextInt(symbols.size()));
                            OrderSide side = (i % 2 == 0 || rng.nextBoolean()) ? OrderSide.BUY : OrderSide.SELL;
                            int qty = 1 + rng.nextInt(5);
                            try {
                                TransactionRecord rec = tradingService.submitOrder(
                                        new TradeRequest(userId, sym, side, OrderType.MARKET, qty, null),
                                        false
                                );
                                if (rec.status() == OrderStatus.FILLED) {
                                    filled.incrementAndGet();
                                    filledRecords.add(rec);
                                    if (traces.size() < 24) {
                                        traces.add(String.format("[%s] FILLED %s %d %s @ INR %s (net %s, tx #%d)",
                                                rec.threadName(), side, qty, sym,
                                                rec.executedPrice().toPlainString(),
                                                (rec.netAmount() != null ? rec.netAmount() : rec.totalAmount()).toPlainString(),
                                                rec.id()));
                                    }
                                }
                            } catch (MarketException ex) {
                                rejected.incrementAndGet();
                                if (traces.size() < 24) {
                                    traces.add(String.format("[stress-bot-%d] REJECTED %s %d %s -> %s",
                                            workerIndex + 1, side, qty, sym, ex.getErrorCode()));
                                }
                            }
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }

            // Release all threads simultaneously to maximize lock contention.
            startGate.countDown();
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception ex) {
                    throw new InvalidOrderException("Stress test worker failed: " + ex.getMessage());
                }
            }
        } finally {
            pool.shutdownNow();
        }

        long durationMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        PortfolioSummary after = tradingService.getPortfolioSummary(userId);
        BigDecimal finalCash = after.cashBalance();

        // Exact mathematical reconciliation from filled trades during this run (including statutory charges)
        BigDecimal netCashDelta = BigDecimal.ZERO;
        synchronized (filledRecords) {
            for (TransactionRecord rec : filledRecords) {
                BigDecimal netCashImpact = rec.netAmount() != null ? rec.netAmount() : rec.totalAmount();
                if (rec.side() == OrderSide.BUY) {
                    netCashDelta = netCashDelta.subtract(netCashImpact);
                } else {
                    netCashDelta = netCashDelta.add(netCashImpact);
                }
            }
        }
        BigDecimal expectedCash = initialCash.add(netCashDelta).setScale(2, RoundingMode.HALF_UP);
        boolean cashReconciled = expectedCash.compareTo(finalCash) == 0;

        boolean nonNegativeCash = finalCash.compareTo(BigDecimal.ZERO) >= 0;
        boolean nonNegativeShares = after.positions().stream().allMatch(p -> p.quantity() > 0);
        boolean nonNegativeVerified = nonNegativeCash && nonNegativeShares;
        boolean integrityVerified = cashReconciled && nonNegativeVerified;

        int totalAttempted = threadCount * ordersPerThread;
        double throughput = Math.round((totalAttempted * 1000.0 / durationMs) * 10.0) / 10.0;

        return new ConcurrencyReport(
                userId,
                symbols,
                threadCount,
                ordersPerThread,
                totalAttempted,
                filled.get(),
                rejected.get(),
                durationMs,
                throughput,
                initialCash,
                finalCash,
                expectedCash,
                cashReconciled,
                nonNegativeVerified,
                integrityVerified,
                List.copyOf(traces)
        );
    }

    public record MultiUserLoadReport(
            int usersTested,
            int totalThreads,
            int totalAttempted,
            int totalFilled,
            int totalRejected,
            long durationMs,
            double combinedThroughputPerSec,
            boolean allAccountsReconciled,
            List<ConcurrencyReport> userReports
    ) {
    }

    /** Executes parallel multi-user load stress across multiple independent Demat accounts simultaneously. */
    public MultiUserLoadReport runMultiUserLoadTest(List<Long> userIds, int threadsPerUser, int ordersPerThread, List<String> symbols)
            throws MarketException {
        if (userIds == null || userIds.isEmpty()) {
            throw new InvalidOrderException("At least one user ID is required for multi-user load test");
        }
        int safeThreadsPerUser = Math.max(2, Math.min(threadsPerUser, 16));
        int safeOrders = Math.max(1, Math.min(ordersPerThread, 30));

        ExecutorService pool = Executors.newFixedThreadPool(userIds.size(), new ThreadFactoryWithPrefix("multi-user-load-"));
        long startNanos = System.nanoTime();
        List<Future<ConcurrencyReport>> futures = new ArrayList<>(userIds.size());
        try {
            for (Long uid : userIds) {
                futures.add(pool.submit(() -> runStressTest(uid, safeThreadsPerUser, safeOrders, symbols)));
            }
            List<ConcurrencyReport> reports = new ArrayList<>(userIds.size());
            int totalAttempted = 0;
            int totalFilled = 0;
            int totalRejected = 0;
            boolean allOk = true;
            for (Future<ConcurrencyReport> f : futures) {
                ConcurrencyReport rep = f.get();
                reports.add(rep);
                totalAttempted += rep.totalAttempted();
                totalFilled += rep.filledCount();
                totalRejected += rep.rejectedCount();
                if (!rep.integrityVerified()) {
                    allOk = false;
                }
            }
            long durationMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            double combinedThroughput = Math.round((totalAttempted * 1000.0 / durationMs) * 10.0) / 10.0;
            return new MultiUserLoadReport(
                    userIds.size(),
                    userIds.size() * safeThreadsPerUser,
                    totalAttempted,
                    totalFilled,
                    totalRejected,
                    durationMs,
                    combinedThroughput,
                    allOk,
                    reports
            );
        } catch (Exception ex) {
            throw new InvalidOrderException("Multi-user load test failed: " + ex.getMessage());
        } finally {
            pool.shutdownNow();
        }
    }

    private static final class ThreadFactoryWithPrefix implements java.util.concurrent.ThreadFactory {
        private final String prefix;
        private final AtomicInteger counter = new AtomicInteger(1);

        private ThreadFactoryWithPrefix(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, prefix + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    }
}

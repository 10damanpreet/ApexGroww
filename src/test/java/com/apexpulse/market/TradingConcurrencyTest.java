package com.apexpulse.market;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.engine.ConcurrencyStressService;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.exception.InsufficientFundsException;
import com.apexpulse.market.exception.InsufficientSharesException;
import com.apexpulse.market.exception.MarketClosedException;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.model.ConcurrencyReport;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.UserAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TradingConcurrencyTest {

    @TempDir
    Path tempDir;

    @Test
    void simultaneousHighContentionTradesPreserveExactCashAndShareInvariants() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:conc_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {

                UserAccount.UserAccountSnapshot trader =
                        trading.createUser("stress_user", "Stress Tester", new BigDecimal("50000.00"));

                ConcurrencyStressService stress = new ConcurrencyStressService(trading, market);
                ConcurrencyReport report = stress.runStressTest(
                        trader.id(), 24, 12, List.of("RELIANCE.NS", "TCS.NS", "HDFCBANK.NS"));

                assertEquals(24 * 12, report.totalAttempted());
                assertTrue(report.filledCount() > 0);
                assertTrue(report.cashReconciled(), "Cash must match ledger sum exactly");
                assertTrue(report.nonNegativeBalancesVerified(), "Cash and shares must never go negative");
                assertTrue(report.integrityVerified());
            }
        }
    }

    @Test
    void concurrentOverdrawProtectionAllowsOnlyExactAffordableOrders() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:overdraw_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {

                market.setRunning(true);
                // ITC.NS initial price is INR 478.00 -> INR 2,000 allows at most 4 shares (4 * 478 = INR 1,912.00)
                UserAccount.UserAccountSnapshot buyer =
                        trading.createUser("tight_budget", "Budget Buyer", new BigDecimal("2000.00"));

                int threads = 20;
                CountDownLatch gate = new CountDownLatch(1);
                ExecutorService pool = Executors.newFixedThreadPool(threads);
                AtomicInteger fills = new AtomicInteger();
                AtomicInteger insufficientFunds = new AtomicInteger();

                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(() -> {
                        try {
                            gate.await();
                            trading.submitOrder(new TradeRequest(
                                    buyer.id(), "ITC.NS", OrderSide.BUY, OrderType.MARKET, 1, null));
                            fills.incrementAndGet();
                        } catch (InsufficientFundsException ife) {
                            insufficientFunds.incrementAndGet();
                        } catch (Exception ex) {
                            fail("Unexpected exception: " + ex);
                        }
                    }));
                }
                gate.countDown();
                for (Future<?> f : futures) {
                    f.get();
                }
                pool.shutdownNow();

                assertEquals(4, fills.get());
                assertEquals(16, insufficientFunds.get());

                PortfolioSummary summary = trading.getPortfolioSummary(buyer.id());
                assertTrue(summary.cashBalance().compareTo(new BigDecimal("88.00")) < 0
                                && summary.cashBalance().compareTo(new BigDecimal("84.00")) >= 0,
                        "Remaining cash should equal 88.00 minus statutory NSE/STT/GST/Stamp charges: was " + summary.cashBalance());
                assertTrue(summary.totalChargesPaid().compareTo(BigDecimal.ZERO) > 0);
                assertEquals(1, summary.positions().size());
                assertEquals(4, summary.positions().get(0).quantity());

                // Also verify selling more than owned throws InsufficientSharesException
                assertThrows(InsufficientSharesException.class, () ->
                        trading.submitOrder(new TradeRequest(
                                buyer.id(), "ITC.NS", OrderSide.SELL, OrderType.MARKET, 5, null)));

                // Verify paused market blocks trading with MarketClosedException
                market.setRunning(false);
                assertThrows(MarketClosedException.class, () ->
                        trading.submitOrder(new TradeRequest(
                                buyer.id(), "ITC.NS", OrderSide.SELL, OrderType.MARKET, 1, null)));
            }
        }
    }
}

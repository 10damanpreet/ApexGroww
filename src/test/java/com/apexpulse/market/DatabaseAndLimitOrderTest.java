package com.apexpulse.market;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TechnicalAnalysisService;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.exception.InvalidOrderException;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.model.MutualFundHolding;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.SipPlan;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.TechnicalIndicators;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.TransactionRecord;
import com.apexpulse.market.model.UserAccount;
import com.apexpulse.market.model.WatchlistRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseAndLimitOrderTest {

    @TempDir
    Path tempDir;

    @Test
    void jdbcPersistsPortfolioAcrossEngineRestartAndExecutesTriggeredLimitOrders() throws Exception {
        String dbFile = tempDir.resolve("persist_db").toString().replace("\\", "/");
        String jdbcUrl = "jdbc:h2:file:" + dbFile + ";DB_CLOSE_ON_EXIT=FALSE";
        long userId;
        long pendingOrderId;

        // Session 1: Create trader, place BUY, place resting BUY LIMIT below current price
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {

                UserAccount.UserAccountSnapshot trader =
                        trading.createUser("persist_trader", "Persistent Trader", new BigDecimal("25000.00"));
                userId = trader.id();

                TransactionRecord buyFill = trading.submitOrder(new TradeRequest(
                        userId, "TCS.NS", OrderSide.BUY, OrderType.MARKET, 3, null));
                assertEquals(OrderStatus.FILLED, buyFill.status());

                // Resting BUY LIMIT well below current RELIANCE.NS price (1385.00)
                TransactionRecord restingLimit = trading.submitOrder(new TradeRequest(
                        userId, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 3, new BigDecimal("1200.00")));
                assertEquals(OrderStatus.PENDING, restingLimit.status());
                pendingOrderId = restingLimit.id();
            }
        }

        // Session 2: Re-open H2 file DB from scratch and verify state survived & limit executes when price drops
        try (DatabaseManager db2 = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService2 = new MarketFileService(tempDir);
            UserDao userDao2 = new UserDao(db2);
            StockDao stockDao2 = new StockDao(db2);
            PortfolioDao portfolioDao2 = new PortfolioDao(db2);
            TransactionDao txDao2 = new TransactionDao(db2);

            try (MarketSimulatorEngine market2 = new MarketSimulatorEngine(stockDao2, fileService2);
                 TradingService trading2 = new TradingService(db2, userDao2, portfolioDao2, txDao2, market2, fileService2)) {

                PortfolioSummary beforeTick = trading2.getPortfolioSummary(userId);
                assertEquals(1, beforeTick.positions().size());
                assertEquals("TCS.NS", beforeTick.positions().get(0).symbol());
                assertEquals(3, beforeTick.positions().get(0).quantity());
                assertEquals(1, beforeTick.pendingOrders().size());
                assertEquals(pendingOrderId, beforeTick.pendingOrders().get(0).id());

                // Drop RELIANCE.NS below 1200 limit and trigger limit matching
                Stock reliance = market2.getStock("RELIANCE.NS");
                reliance.applySimulatedTick(new BigDecimal("1190.50"), 1000L, Instant.now());
                trading2.processPendingLimitOrders();

                PortfolioSummary afterLimit = trading2.getPortfolioSummary(userId);
                assertEquals(0, afterLimit.pendingOrders().size());
                assertEquals(2, afterLimit.positions().size());
                assertTrue(afterLimit.positions().stream()
                        .anyMatch(p -> "RELIANCE.NS".equals(p.symbol()) && p.quantity() == 3));

                // Place GTT / Stop-Loss SELL trigger below current TCS.NS price (3940.00) -> triggers at 3800
                TransactionRecord slOrder = trading2.submitOrder(new TradeRequest(
                        userId, "TCS.NS", OrderSide.SELL, OrderType.STOP_LOSS, 1, new BigDecimal("3800.00")));
                assertEquals(OrderStatus.PENDING, slOrder.status());

                // Drop TCS.NS to 3790.00 and trigger Stop-Loss matcher
                Stock tcs = market2.getStock("TCS.NS");
                tcs.applySimulatedTick(new BigDecimal("3790.00"), 500L, Instant.now());
                trading2.processPendingLimitOrders();

                PortfolioSummary afterSl = trading2.getPortfolioSummary(userId);
                assertEquals(2, afterSl.positions().stream()
                        .filter(p -> "TCS.NS".equals(p.symbol()))
                        .findFirst().orElseThrow().quantity());

                // Place Advance AMO order and execute AMO queue
                TransactionRecord amoOrder = trading2.submitOrder(new TradeRequest(
                        userId, "INFY.NS", OrderSide.BUY, OrderType.AMO, 2, null));
                assertEquals(OrderStatus.PENDING, amoOrder.status());
                assertFalse(trading2.executeQueuedAmoOrders(userId).isEmpty());
                assertTrue(trading2.getPortfolioSummary(userId).positions().stream()
                        .anyMatch(p -> "INFY.NS".equals(p.symbol()) && p.quantity() == 2));
            }
        }
    }

    @Test
    void technicalsWatchlistsIndexBlockAndMutualFundSipsWorkAndPersist() throws Exception {
        // 1. Technical Analysis calculation on rising series
        TechnicalAnalysisService techService = new TechnicalAnalysisService();
        List<PriceTick> risingTicks = new ArrayList<>();
        Instant start = Instant.now().minus(60, ChronoUnit.DAYS);
        for (int i = 0; i < 60; i++) {
            BigDecimal close = BigDecimal.valueOf(1000.0 + i * 10.0);
            risingTicks.add(new PriceTick(
                    start.plus(i, ChronoUnit.DAYS),
                    close.subtract(BigDecimal.valueOf(5)),
                    close.add(BigDecimal.valueOf(8)),
                    close.subtract(BigDecimal.valueOf(9)),
                    close,
                    100_000L + i * 1000L
            ));
        }
        TechnicalIndicators tech = techService.analyze("RELIANCE.NS", new BigDecimal("1600.00"), risingTicks);
        assertEquals("Strongly Bullish", tech.rating());
        assertTrue(tech.rsi14() > 55.0);
        assertTrue(tech.movingAverages().size() >= 6);
        assertTrue(tech.support1().compareTo(tech.pivotPoint()) < 0);
        assertTrue(tech.resistance1().compareTo(tech.pivotPoint()) > 0);

        String dbFile = tempDir.resolve("mf_watchlist_db").toString().replace("\\", "/");
        String jdbcUrl = "jdbc:h2:file:" + dbFile + ";DB_CLOSE_ON_EXIT=FALSE";
        long userId;
        long customWlId;
        long sipId;

        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {

                // 2. Indices resolve in MarketSimulatorEngine, step in SIMULATED mode, and 1W..5Y span distinct horizons
                assertEquals("^BSESN", market.getStock("^BSESN").getSymbol());
                assertEquals("^NSEI", market.getStock("^NSEI").getSymbol());
                var hist1M = market.getChartHistory("RELIANCE.NS", "1M");
                var hist5Y = market.getChartHistory("RELIANCE.NS", "5Y");
                assertTrue(hist5Y.size() >= 50);
                assertTrue(java.time.Duration.between(hist5Y.get(0).timestamp(), hist5Y.get(hist5Y.size() - 1).timestamp()).toDays() > 365);
                assertTrue(java.time.Duration.between(hist1M.get(0).timestamp(), hist1M.get(hist1M.size() - 1).timestamp()).toDays() >= 20);
                market.stepMarketTick(null);
                assertNotNull(market.getMarketIndices().get(0).updatedAt());

                UserAccount.UserAccountSnapshot user = trading.createUser(
                        "groww_investor", "Groww Investor", "ABCDE1234F", "9876543210", "Groww@1234",
                        new BigDecimal("50000.00"));
                userId = user.id();

                assertThrows(InvalidOrderException.class, () -> trading.submitOrder(
                        new TradeRequest(userId, "^BSESN", OrderSide.BUY, OrderType.MARKET, 1, null)));

                // 3. Named watchlists CRUD
                List<WatchlistRecord> initialWls = trading.getWatchlists(userId);
                assertEquals(1, initialWls.size());
                assertEquals("My Watchlist", initialWls.get(0).name());

                WatchlistRecord customWl = trading.createWatchlist(userId, "Long Term Tech");
                customWlId = customWl.id();
                List<WatchlistRecord> afterAdd = trading.addToWatchlist(customWlId, userId, "INFY.NS");
                assertTrue(afterAdd.stream().anyMatch(w -> w.id() == customWlId && w.symbols().contains("INFY.NS")));

                // 4. Mutual Funds Lumpsum & SIP
                MutualFundHolding mfHolding = trading.investMutualFundLumpsum(userId, "122639", new BigDecimal("5000.00"));
                assertEquals("122639", mfHolding.schemeCode());
                assertTrue(mfHolding.units().compareTo(BigDecimal.ZERO) > 0);

                SipPlan sip = trading.createSipPlan(userId, "120716", new BigDecimal("1000.00"), 10, true);
                sipId = sip.id();
                assertEquals(1, sip.installmentsPaid());
                assertEquals("ACTIVE", sip.status());

                SipPlan afterSecond = trading.executeSipInstallment(sipId, userId);
                assertEquals(2, afterSecond.installmentsPaid());

                List<SipPlan> paused = trading.updateSipStatus(sipId, userId, "PAUSED");
                assertEquals("PAUSED", paused.stream().filter(s -> s.id() == sipId).findFirst().orElseThrow().status());

                // Redeem half of Parag Parikh units
                BigDecimal halfUnits = mfHolding.units().divide(new BigDecimal("2"), 4, java.math.RoundingMode.DOWN);
                List<MutualFundHolding> remainingMf = trading.redeemMutualFund(userId, "122639", halfUnits);
                assertTrue(remainingMf.stream().anyMatch(h -> h.schemeCode().equals("122639")
                        && h.units().compareTo(mfHolding.units()) < 0));
            }
        }

        // Verify persistence after H2 reopen
        try (DatabaseManager db2 = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService2 = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market2 = new MarketSimulatorEngine(new StockDao(db2), fileService2);
                 TradingService trading2 = new TradingService(db2, new UserDao(db2), new PortfolioDao(db2),
                         new TransactionDao(db2), market2, fileService2)) {
                List<WatchlistRecord> wls2 = trading2.removeFromWatchlist(customWlId, userId, "INFY.NS");
                assertTrue(wls2.stream().anyMatch(w -> w.id() == customWlId && !w.symbols().contains("INFY.NS")));
                assertEquals(2, trading2.getMutualFundHoldings(userId).size());
                assertEquals(2, trading2.getSipPlans(userId).stream()
                        .filter(s -> s.id() == sipId).findFirst().orElseThrow().installmentsPaid());
            }
        }
    }
}

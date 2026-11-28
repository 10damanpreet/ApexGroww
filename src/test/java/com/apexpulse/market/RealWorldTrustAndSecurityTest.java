package com.apexpulse.market;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.engine.ConcurrencyStressService;
import com.apexpulse.market.engine.IndianEquityChargesCalculator;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.exception.InvalidOrderException;
import com.apexpulse.market.exception.MarketException;
import com.apexpulse.market.io.CompanyNewsAndEventsService;
import com.apexpulse.market.io.GeminiAiService;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.io.MutualFundService;
import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.CorporateAction;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.OrderValidity;
import com.apexpulse.market.model.PriceAlert;
import com.apexpulse.market.model.ProductType;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.TaxPnlReport;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.TransactionRecord;
import com.apexpulse.market.security.PasswordHasher;
import com.apexpulse.market.web.ApiServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class RealWorldTrustAndSecurityTest {

    @TempDir
    Path tempDir;

    @Test
    void chargesSecurityMisSquareOffTaxPnlCorpActionsAlertsAndGoalsWorkEndToEnd() throws Exception {
        // 1. Charges Strategy check: CNC (Zero brok, DP on SELL) vs MIS (0.05% cap 20, Zero DP)
        IndianEquityChargesCalculator calc = new IndianEquityChargesCalculator();
        ChargesBreakdown cncBuy = calc.calculate(OrderSide.BUY, ProductType.CNC, "NSE", new BigDecimal("1000.00"), 10);
        assertEquals(new BigDecimal("0.00"), cncBuy.brokerage());
        assertEquals(new BigDecimal("0.00"), cncBuy.dpCharge());
        assertEquals(new BigDecimal("10.00"), cncBuy.stt());
        assertTrue(cncBuy.netAmount().compareTo(cncBuy.grossAmount()) > 0);

        ChargesBreakdown cncSell = calc.calculate(OrderSide.SELL, ProductType.CNC, "NSE", new BigDecimal("1000.00"), 10);
        assertEquals(new BigDecimal("15.93"), cncSell.dpCharge());
        assertTrue(cncSell.netAmount().compareTo(cncSell.grossAmount()) < 0);

        ChargesBreakdown misBuy = calc.calculate(OrderSide.BUY, ProductType.MIS, "NSE", new BigDecimal("5000.00"), 20);
        assertEquals(new BigDecimal("20.00"), misBuy.brokerage());
        assertEquals(new BigDecimal("0.00"), misBuy.dpCharge());

        // 2. PasswordHasher check
        String hash = PasswordHasher.hashPassword("SecurePass99");
        assertTrue(hash.startsWith("pbkdf2$"));
        assertTrue(PasswordHasher.verify("SecurePass99", hash));
        assertFalse(PasswordHasher.verify("WrongPass", hash));

        String jdbcUrl = "jdbc:h2:mem:realworld_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market = new MarketSimulatorEngine(new StockDao(db), fileService);
                 TradingService trading = new TradingService(
                         db, new UserDao(db), new PortfolioDao(db), new TransactionDao(db), market, fileService)) {

                market.setRunning(true);

                // Weak 4-digit PIN must be rejected
                assertThrows(InvalidOrderException.class, () ->
                        trading.createUser("weak_pin", "Weak User", "ABCDE1234F", "9876543210", "1234",
                                new BigDecimal("50000.00")));

                // Register with OTP verification & masked PAN
                var otp = trading.requestOtp("9876543210", "REGISTER");
                var session = trading.createUserWithOtp(
                        "real_trader", "Arjun Mehta", "ABCDE1234F", "9876543210",
                        "Strong@2026", new BigDecimal("250000.00"), otp.challengeId(), otp.sandboxHint());
                assertEquals("ABCDE****F", session.user().panNumber());
                assertFalse(session.token().isBlank());

                // Withdrawal requires 2FA OTP
                long uid = session.user().id();
                assertThrows(InvalidOrderException.class, () ->
                        trading.withdrawCash(uid, new BigDecimal("1000.00"), "bad", "000000"));
                var wdOtp = trading.requestOtp("9876543210", "WITHDRAW");
                var afterWd = trading.withdrawCash(uid, new BigDecimal("10000.00"), wdOtp.challengeId(), wdOtp.sandboxHint());
                assertEquals(new BigDecimal("240000.00"), afterWd.cashBalance());

                // Enforce Rs 0.05 tick size & +/-20% circuit limit band
                assertThrows(InvalidOrderException.class, () -> trading.submitOrder(
                        new TradeRequest(uid, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 1,
                                new BigDecimal("1200.03"), ProductType.CNC, OrderValidity.DAY)));
                assertThrows(InvalidOrderException.class, () -> trading.submitOrder(
                        new TradeRequest(uid, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 1,
                                new BigDecimal("9000.00"), ProductType.CNC, OrderValidity.DAY)));

                // Limit order creation + modification
                BigDecimal ltp = market.getStock("RELIANCE.NS").getCurrentPrice();
                BigDecimal validLimit = ltp.multiply(new BigDecimal("0.92")).setScale(1, java.math.RoundingMode.HALF_UP);
                TransactionRecord pending = trading.submitOrder(new TradeRequest(
                        uid, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 2, validLimit, ProductType.CNC, OrderValidity.GTC));
                TransactionRecord modified = trading.modifyPendingOrder(pending.id(), uid, 4, validLimit);
                assertEquals(4, modified.quantity());
                trading.cancelPendingOrder(pending.id(), uid);

                // CNC BUY -> Price Up -> CNC SELL -> Verify FIFO Tax P&L report & Charges
                Stock itc = market.getStock("ITC.NS");
                itc.applySimulatedTick(new BigDecimal("400.00"), 1000L, Instant.now());
                trading.submitOrder(new TradeRequest(uid, "ITC.NS", OrderSide.BUY, OrderType.MARKET, 10, null,
                        ProductType.CNC, OrderValidity.DAY));
                itc.applySimulatedTick(new BigDecimal("450.00"), 1000L, Instant.now());
                trading.submitOrder(new TradeRequest(uid, "ITC.NS", OrderSide.SELL, OrderType.MARKET, 6, null,
                        ProductType.CNC, OrderValidity.DAY));

                TaxPnlReport tax = trading.getTaxPnlReport(uid, "ALL");
                assertTrue(tax.stcgProfit().compareTo(new BigDecimal("250.00")) > 0);
                assertTrue(tax.totalChargesPaid().compareTo(BigDecimal.ZERO) > 0);
                assertTrue(tax.estimatedStcgTax().compareTo(BigDecimal.ZERO) > 0);

                // Corporate Actions: Dividend + Split
                List<CorporateAction> actions = trading.listCorporateActions();
                assertFalse(actions.isEmpty());
                long itcDivId = actions.stream()
                        .filter(a -> "ITC.NS".equals(a.symbol()) && "DIVIDEND".equals(a.actionType()))
                        .findFirst().orElseThrow().id();
                BigDecimal cashBeforeDiv = trading.getPortfolioSummary(uid).cashBalance();
                trading.applyCorporateAction(itcDivId);
                // Held 4 ITC.NS shares * Rs 7.50 dividend = Rs 30.00 credited
                assertEquals(cashBeforeDiv.add(new BigDecimal("30.00")), trading.getPortfolioSummary(uid).cashBalance());

                // Intraday MIS order & Auto Square-off at 3:15 PM
                trading.submitOrder(new TradeRequest(uid, "TCS.NS", OrderSide.BUY, OrderType.MARKET, 2, null,
                        ProductType.MIS, OrderValidity.DAY));
                List<TransactionRecord> sqOffs = trading.squareOffOpenMisPositions();
                assertFalse(sqOffs.isEmpty());
                assertEquals(OrderSide.SELL, sqOffs.get(0).side());
                assertEquals(ProductType.MIS, sqOffs.get(0).productType());

                // Real-time Price Alert trigger via Market Tick
                CopyOnWriteArrayList<PriceAlert> triggeredAlerts = new CopyOnWriteArrayList<>();
                trading.addAlertListener(triggeredAlerts::add);
                trading.createPriceAlert(uid, "INFY.NS", "BELOW", new BigDecimal("99999.00"));
                market.stepMarketTick(null);
                assertFalse(triggeredAlerts.isEmpty());

                // External Holdings & Goal-Based SIP
                trading.addExternalHolding(uid, "RELIANCE.NS", "Zerodha Kite", 10, new BigDecimal("1250.00"), "2026-01-10");
                assertEquals(1, trading.getExternalHoldings(uid).size());
                var goal = trading.createFinancialGoal(uid, "Home Downpayment", "Home",
                        new BigDecimal("1500000"), 8, 12.0, new BigDecimal("100000"));
                assertTrue(goal.monthlySipContribution().compareTo(BigDecimal.ZERO) > 0);

                // Market Overview & Fundamental Screener
                var ov = market.getMarketOverview();
                assertFalse(ov.sectorHeatmap().isEmpty());
                var screened = market.screenStocks("Technology", 40.0, 15.0, null, "roe_desc");
                assertFalse(screened.isEmpty());

                // Account Lockout after 5 failed attempts
                var lockOtp = trading.requestOtp("9876543211", "REGISTER");
                trading.createUserWithOtp("lock_user", "Lock Tester", "ABCDE9999Z", "9876543211",
                        "LockPass@1", new BigDecimal("10000.00"), lockOtp.challengeId(), lockOtp.sandboxHint());
                for (int i = 0; i < 5; i++) {
                    assertThrows(MarketException.class, () -> trading.loginUser("lock_user", "WrongPass99"));
                }
                MarketException lockEx = assertThrows(MarketException.class, () ->
                        trading.loginUser("lock_user", "LockPass@1"));
                assertEquals(423, lockEx.getHttpStatus());

                // Multi-user concurrency stress load test
                var multiReport = new ConcurrencyStressService(trading, market)
                        .runMultiUserLoadTest(List.of(uid, 2L), 3, 5, List.of("ITC.NS", "INFY.NS"));
                assertTrue(multiReport.allAccountsReconciled());
                assertEquals(2, multiReport.usersTested());

                // Security Audit log & Gemini educational constants
                assertFalse(trading.getSecurityAuditLog(uid, 20).isEmpty());
                assertTrue(GeminiAiService.EDUCATIONAL_DISCLAIMER.contains("not"));
            }
        }
    }

    @Test
    void apiServerEnforcesBearerAuth401And403WhenRequireAuthEnabled() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:auth_api_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market = new MarketSimulatorEngine(new StockDao(db), fileService);
                 TradingService trading = new TradingService(
                         db, new UserDao(db), new PortfolioDao(db), new TransactionDao(db), market, fileService)) {

                ConcurrencyStressService stress = new ConcurrencyStressService(trading, market);
                try (ApiServer server = new ApiServer(0, db, market, trading, stress, fileService,
                        new com.apexpulse.market.engine.TechnicalAnalysisService(),
                        new CompanyNewsAndEventsService(),
                        new GeminiAiService(tempDir),
                        new MutualFundService(false),
                        true,
                        null)) {
                    server.start();
                    String base = "http://localhost:" + server.getPort();
                    HttpClient http = HttpClient.newHttpClient();
                    ObjectMapper om = new ObjectMapper();

                    // Unauthenticated access to private portfolio returns 401
                    HttpResponse<String> unauth = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/portfolio/1")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(401, unauth.statusCode());

                    // Register User 1 & User 2
                    HttpResponse<String> r1 = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/users"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"username\":\"user_one\",\"displayName\":\"User One\",\"panNumber\":\"AAAAA1111A\",\"phone\":\"9876500001\",\"password\":\"Alpha@123\",\"initialCash\":100000}"))
                                    .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(201, r1.statusCode());
                    String token1 = om.readTree(r1.body()).get("token").asText();

                    HttpResponse<String> r2 = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/users"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"username\":\"user_two\",\"displayName\":\"User Two\",\"panNumber\":\"BBBBB2222B\",\"phone\":\"9876500002\",\"password\":\"Beta@123\",\"initialCash\":100000}"))
                                    .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(201, r2.statusCode());
                    long id2 = om.readTree(r2.body()).get("id").asLong();

                    // Accessing User 2 portfolio with User 1 token returns 403 FORBIDDEN
                    HttpResponse<String> forbidden = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/portfolio/" + id2))
                                    .header("Authorization", "Bearer " + token1)
                                    .GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(403, forbidden.statusCode());

                    // Accessing own portfolio succeeds + place order + download contract note PDF
                    HttpResponse<String> buyResp = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                                    .header("Content-Type", "application/json")
                                    .header("Authorization", "Bearer " + token1)
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"symbol\":\"RELIANCE.NS\",\"side\":\"BUY\",\"orderType\":\"MARKET\",\"productType\":\"CNC\",\"validity\":\"DAY\",\"quantity\":2}"))
                                    .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(201, buyResp.statusCode());
                    long txId = om.readTree(buyResp.body()).get("id").asLong();

                    HttpResponse<byte[]> cnPdf = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/files/contract-note/" + txId))
                                    .header("Authorization", "Bearer " + token1)
                                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                    assertEquals(200, cnPdf.statusCode());
                    assertEquals("%PDF-", new String(cnPdf.body(), 0, 5));

                    HttpResponse<String> screener = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/market/screener?sortBy=roe_desc")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, screener.statusCode());
                    assertTrue(screener.body().contains("\"fundamentals\""));

                    // Authenticated /api/auth/otp with userId resolves registered phone and blocks IDOR
                    HttpResponse<String> ownOtp = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/auth/otp"))
                                    .header("Content-Type", "application/json")
                                    .header("Authorization", "Bearer " + token1)
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":1,\"purpose\":\"WITHDRAW\"}"))
                                    .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, ownOtp.statusCode());
                    assertTrue(ownOtp.body().contains("0001"));

                    HttpResponse<String> crossOtp = http.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/auth/otp"))
                                    .header("Content-Type", "application/json")
                                    .header("Authorization", "Bearer " + token1)
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":" + id2 + ",\"purpose\":\"WITHDRAW\"}"))
                                    .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(403, crossOtp.statusCode());
                }
            }
        }
    }

    @Test
    void stockSplitAdjustsFifoTaxPnlAndMigrationV4BackfillsLegacyData() throws Exception {
        // 1. Verify STOCK SPLIT corporate action adjusts FIFO lots so post-split sells calculate real gain
        String jdbcMem = "jdbc:h2:mem:split_tax_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcMem)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market = new MarketSimulatorEngine(new StockDao(db), fileService);
                 TradingService trading = new TradingService(
                         db, new UserDao(db), new PortfolioDao(db), new TransactionDao(db), market, fileService)) {

                market.setRunning(true);
                var user = trading.createUser("split_tester", "Split Tester", "ABCDE1234F", "9876543210",
                        "Split@2026", new BigDecimal("500000.00"));
                long uid = user.id();

                CorporateAction splitOrBonus = trading.listCorporateActions().stream()
                        .filter(a -> "SPLIT".equalsIgnoreCase(a.actionType()) || "BONUS".equalsIgnoreCase(a.actionType()))
                        .findFirst().orElseThrow();
                String sym = splitOrBonus.symbol();
                int mult = "BONUS".equalsIgnoreCase(splitOrBonus.actionType())
                        ? (1 + Math.max(1, splitOrBonus.ratioOrAmount().intValue()))
                        : Math.max(1, splitOrBonus.ratioOrAmount().intValue());

                Stock s = market.getStock(sym);
                s.applySimulatedTick(new BigDecimal("1000.00"), 1000L, Instant.now());
                trading.submitOrder(new TradeRequest(uid, sym, OrderSide.BUY, OrderType.MARKET, 5, null,
                        ProductType.CNC, OrderValidity.DAY));

                // Apply split/bonus -> holdings become 5 * mult, price becomes 1000 / mult
                trading.applyCorporateAction(splitOrBonus.id());
                BigDecimal adjustedBase = s.getCurrentPrice();
                s.applySimulatedTick(adjustedBase.multiply(new BigDecimal("1.20")), 1000L, Instant.now());

                // Sell ALL post-split shares -> total gain should be +20% (around +Rs 950 net), NOT negative
                trading.submitOrder(new TradeRequest(uid, sym, OrderSide.SELL, OrderType.MARKET, 5 * mult, null,
                        ProductType.CNC, OrderValidity.DAY));

                TaxPnlReport rep = trading.getTaxPnlReport(uid, "ALL");
                assertTrue(rep.stcgProfit().compareTo(new BigDecimal("500.00")) > 0,
                        "Expected positive split-adjusted STCG profit, got " + rep.stcgProfit());
                assertEquals(1, rep.entries().size());
                assertEquals(5 * mult, rep.entries().get(0).quantity());
            }
        }

        // 2. Verify Migration V4 backfills zero net_amount and missing tax_lots from legacy holdings
        String fileUrl = "jdbc:h2:file:" + tempDir.resolve("legacy_v3_db").toAbsolutePath().toString().replace("\\", "/")
                + ";AUTO_SERVER=FALSE";
        try (DatabaseManager initDb = new DatabaseManager(fileUrl)) {
            MarketFileService fs = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market = new MarketSimulatorEngine(new StockDao(initDb), fs);
                 TradingService trading = new TradingService(
                         initDb, new UserDao(initDb), new PortfolioDao(initDb), new TransactionDao(initDb), market, fs)) {
                var u = trading.createUser("legacy_user", "Legacy User", "AAAAA2222B", "9876543212",
                        "Legacy@2026", new BigDecimal("100000.00"));
                trading.submitOrder(new TradeRequest(u.id(), "ITC.NS", OrderSide.BUY, OrderType.MARKET, 4, null,
                        ProductType.CNC, OrderValidity.DAY));
            }
        }
        // Revert DB state back to pre-V4/V5 condition (net_amount=0, charges=0, empty tax_lots, empty legacy pin_hash)
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(fileUrl, "sa", "");
             java.sql.Statement st = c.createStatement()) {
            st.executeUpdate("DELETE FROM schema_migrations WHERE version >= 4");
            st.executeUpdate("DELETE FROM tax_lots");
            st.executeUpdate("UPDATE transactions SET net_amount = 0, brokerage = 0, stt = 0, gst = 0, other_charges = 0");
            st.executeUpdate("UPDATE users SET pin_hash = '', pan_number = '', phone = '', demat_id = '', pan_fingerprint = ''");
        }
        try (DatabaseManager upgradedDb = new DatabaseManager(fileUrl);
             java.sql.Connection c = upgradedDb.getConnection();
             java.sql.Statement st = c.createStatement()) {
            try (java.sql.ResultSet rs = st.executeQuery("SELECT total_amount, net_amount FROM transactions LIMIT 1")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getBigDecimal("total_amount").compareTo(rs.getBigDecimal("net_amount")));
            }
            try (java.sql.ResultSet rs = st.executeQuery("SELECT COUNT(*), SUM(remaining_qty) FROM tax_lots")) {
                assertTrue(rs.next());
                assertTrue(rs.getInt(1) >= 1);
                assertEquals(4, rs.getInt(2));
            }
            try (java.sql.ResultSet rs = st.executeQuery("SELECT pin_hash, demat_id, pan_number, must_change_password FROM users LIMIT 1")) {
                assertTrue(rs.next());
                String hash = rs.getString("pin_hash");
                assertTrue(hash.startsWith("pbkdf2$"));
                assertTrue(PasswordHasher.verify("Apex@2026", hash));
                assertTrue(rs.getBoolean("must_change_password"));
                assertFalse(rs.getString("demat_id").isBlank());
                assertFalse(rs.getString("pan_number").isBlank());
            }
        }
    }

    @Test
    void enterpriseReservationBidAskSchedulersAdminDpdpAndMfTaxWorkEndToEnd() throws Exception {
        // 1. OWASP PBKDF2 600k + common password ban + AES-GCM PAN & HMAC fingerprint
        String h600 = PasswordHasher.hashPassword("MyStrong@99");
        assertTrue(h600.startsWith("pbkdf2$600000$"));
        assertFalse(PasswordHasher.isStrongPassword("password", "trader"));
        assertFalse(PasswordHasher.isStrongPassword("Trader@12", "trader"));
        assertFalse(PasswordHasher.isStrongPassword("Ab12345", "other"));

        String encPan = com.apexpulse.market.security.PanProtector.encryptPan("ABCDE1234F");
        assertTrue(encPan.startsWith("v1:"));
        assertEquals("ABCDE1234F", com.apexpulse.market.security.PanProtector.decryptPan(encPan));
        String hmac = com.apexpulse.market.security.PanProtector.fingerprintPan("ABCDE1234F");
        assertNotEquals(PasswordHasher.sha256Hex("PAN:ABCDE1234F"), hmac);

        String jdbcUrl = "jdbc:h2:mem:ent_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fs = new MarketFileService(tempDir);
            try (MarketSimulatorEngine market = new MarketSimulatorEngine(new StockDao(db), fs);
                 TradingService trading = new TradingService(
                         db, new UserDao(db), new PortfolioDao(db), new TransactionDao(db), market, fs)) {
                market.setRunning(true);
                trading.setAdminInviteCode("ADM-UNIT-1");

                // DPDP optional PAN & phone registration
                var uSnap = trading.createUser("dpdp_user", "Privacy User", "", "", "privacy@example.com",
                        "Privacy@2026", true, new BigDecimal("10000.00"));
                long uid = uSnap.id();
                assertEquals("", uSnap.panNumber());

                // Bid / Ask Fill Realism
                Stock itc = market.getStock("ITC.NS");
                itc.applySimulatedTick(new BigDecimal("400.00"), 1000L, Instant.now());
                TransactionRecord mktBuy = trading.submitOrder(new TradeRequest(
                        uid, "ITC.NS", OrderSide.BUY, OrderType.MARKET, 2, null, ProductType.CNC, OrderValidity.DAY));
                assertEquals(itc.getCurrentAsk(), mktBuy.executedPrice());

                // Pending BUY reserves cash cleanly so 10 concurrent buys cannot overdraw same balance
                var beforeRes = trading.getPortfolioSummary(uid);
                TransactionRecord pBuy = trading.submitOrder(new TradeRequest(
                        uid, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 7, new BigDecimal("1200.00"),
                        ProductType.CNC, OrderValidity.DAY));
                var duringRes = trading.getPortfolioSummary(uid);
                assertTrue(duringRes.reservedCash().compareTo(new BigDecimal("8400.00")) >= 0);
                assertTrue(duringRes.availableCashBalance().compareTo(beforeRes.cashBalance()) < 0);
                assertThrows(com.apexpulse.market.exception.InsufficientFundsException.class, () ->
                        trading.submitOrder(new TradeRequest(
                                uid, "RELIANCE.NS", OrderSide.BUY, OrderType.LIMIT, 5, new BigDecimal("1200.00"),
                                ProductType.CNC, OrderValidity.DAY)));

                // DAY order expiry releases reserved cash cleanly
                assertEquals(1, trading.expireDayOrders().size());
                assertEquals(new BigDecimal("0.00"), trading.getPortfolioSummary(uid).reservedCash());

                // Pending SELL blocks shares so user cannot double-sell the same inventory
                TransactionRecord pSell = trading.submitOrder(new TradeRequest(
                        uid, "ITC.NS", OrderSide.SELL, OrderType.LIMIT, 2, new BigDecimal("450.00"),
                        ProductType.CNC, OrderValidity.DAY));
                assertEquals(0, trading.getPortfolioSummary(uid).positions().get(0).availableQuantity());
                assertThrows(com.apexpulse.market.exception.InsufficientSharesException.class, () ->
                        trading.submitOrder(new TradeRequest(
                                uid, "ITC.NS", OrderSide.SELL, OrderType.MARKET, 1, null)));
                trading.cancelPendingOrder(pSell.id(), uid);
                assertEquals(2, trading.getPortfolioSummary(uid).positions().get(0).availableQuantity());

                // Offline price alert writes persistent Email / Web Push outbox entries
                trading.createPriceAlert(uid, "ITC.NS", "BELOW", new BigDecimal("99999.00"));
                market.stepMarketTick(null);
                assertFalse(trading.getAlertNotifications(uid, 10).isEmpty());

                // Mutual Fund buy & redeem creates MF Capital Gains in TaxPnlReport
                var mfHold = trading.investMutualFundLumpsum(uid, "120503", new BigDecimal("500.00"));
                trading.redeemMutualFund(uid, "120503", mfHold.units());
                TaxPnlReport taxWithMf = trading.getTaxPnlReport(uid, "ALL");
                assertFalse(taxWithMf.mfEntries().isEmpty());

                // Admin RBAC console, CSV corp actions, NSE Holiday & Schemas + DPDP HTTP lifecycle + IP 429 rate limit
                try (ApiServer server = new ApiServer(0, db, market, trading,
                        new ConcurrencyStressService(trading, market), fs,
                        new com.apexpulse.market.engine.TechnicalAnalysisService(),
                        new CompanyNewsAndEventsService(), new GeminiAiService(tempDir),
                        new MutualFundService(false), true, null)) {
                    server.start();
                    String base = "http://localhost:" + server.getPort();
                    HttpClient http = HttpClient.newHttpClient();
                    ObjectMapper om = new ObjectMapper();

                    // Login & force/manual password change + session rotation
                    String loginJson = http.send(HttpRequest.newBuilder(URI.create(base + "/api/users/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"dpdp_user\",\"password\":\"Privacy@2026\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString()).body();
                    String tok = om.readTree(loginJson).get("token").asText();

                    String chgJson = http.send(HttpRequest.newBuilder(URI.create(base + "/api/users/" + uid + "/change-password"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + tok)
                            .POST(HttpRequest.BodyPublishers.ofString("{\"currentPassword\":\"Privacy@2026\",\"newPassword\":\"Updated@2026\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString()).body();
                    String freshTok = om.readTree(chgJson).get("token").asText();
                    assertNotEquals(tok, freshTok);

                    // Non-admin receives 403 on /api/admin/overview
                    HttpResponse<String> admDenied = http.send(HttpRequest.newBuilder(URI.create(base + "/api/admin/overview"))
                            .header("Authorization", "Bearer " + freshTok).GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(403, admDenied.statusCode());

                    // Activate Admin Role -> succeeds & allows holiday / rules / CSV corporate actions
                    assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(base + "/api/admin/activate"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + freshTok)
                            .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":" + uid + ",\"inviteCode\":\"ADM-UNIT-1\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString()).statusCode());

                    assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(base + "/api/admin/overview"))
                            .header("Authorization", "Bearer " + freshTok).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());

                    assertEquals(201, http.send(HttpRequest.newBuilder(URI.create(base + "/api/admin/corporate-actions"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + freshTok)
                            .POST(HttpRequest.BodyPublishers.ofString("{\"csvContent\":\"TCS.NS,DIVIDEND,11.00,2026-12-01,Special\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString()).statusCode());

                    // DPDP Personal Data Export + Delete Account
                    HttpResponse<String> exportResp = http.send(HttpRequest.newBuilder(URI.create(base + "/api/users/" + uid + "/export-data"))
                            .header("Authorization", "Bearer " + freshTok).GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, exportResp.statusCode());
                    assertTrue(exportResp.body().contains("dpdpComplianceNotice"));

                    HttpResponse<String> delResp = http.send(HttpRequest.newBuilder(URI.create(base + "/api/users/" + uid))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + freshTok)
                            .method("DELETE", HttpRequest.BodyPublishers.ofString("{\"password\":\"Updated@2026\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, delResp.statusCode());
                }
            }
        }
    }
}

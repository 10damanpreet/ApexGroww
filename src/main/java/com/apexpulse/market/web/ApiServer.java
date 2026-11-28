package com.apexpulse.market.web;

import com.apexpulse.market.config.AppConfig;
import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.engine.ConcurrencyStressService;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TechnicalAnalysisService;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.exception.InvalidOrderException;
import com.apexpulse.market.exception.MarketException;
import com.apexpulse.market.io.CompanyNewsAndEventsService;
import com.apexpulse.market.io.GeminiAiService;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.io.MutualFundService;
import com.apexpulse.market.model.CompanyNewsItem;
import com.apexpulse.market.model.ConcurrencyReport;
import com.apexpulse.market.model.MarketFeedMode;
import com.apexpulse.market.model.MarketNewsEvent;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.MutualFundHolding;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.OrderValidity;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.ProductType;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.TaxPnlReport;
import com.apexpulse.market.model.TechnicalIndicators;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.TransactionRecord;
import com.apexpulse.market.model.UserAccount;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Embedded HTTP REST + Server-Sent Events (SSE) + static SPA server powered by JDK HttpServer
 * and named Java 21 virtual threads.
 */
public class ApiServer implements AutoCloseable {
    private static final Map<String, String> MIME_TYPES = Map.ofEntries(
            Map.entry(".html", "text/html; charset=utf-8"),
            Map.entry(".js", "application/javascript; charset=utf-8"),
            Map.entry(".mjs", "application/javascript; charset=utf-8"),
            Map.entry(".css", "text/css; charset=utf-8"),
            Map.entry(".json", "application/json; charset=utf-8"),
            Map.entry(".webmanifest", "application/manifest+json; charset=utf-8"),
            Map.entry(".svg", "image/svg+xml"),
            Map.entry(".png", "image/png"),
            Map.entry(".ico", "image/x-icon"),
            Map.entry(".woff2", "font/woff2")
    );

    private final HttpServer server;
    private final ObjectMapper mapper;
    private final DatabaseManager db;
    private final MarketSimulatorEngine market;
    private final TradingService trading;
    private final ConcurrencyStressService stressService;
    private final MarketFileService fileService;
    private final TechnicalAnalysisService technicals;
    private final CompanyNewsAndEventsService newsService;
    private final GeminiAiService geminiService;
    private final MutualFundService mutualFundService;
    private final boolean requireAuth;
    private final boolean httpsEnabled;

    private final SseBroadcaster sseBroadcaster = new SseBroadcaster();
    private final ConcurrentHashMap<String, Deque<Long>> ipAuthRateWindows = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sseKeepalive = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-keepalive");
        t.setDaemon(true);
        return t;
    });
    private final long startedAtMs = System.currentTimeMillis();

    public ApiServer(
            int port,
            DatabaseManager db,
            MarketSimulatorEngine market,
            TradingService trading,
            ConcurrencyStressService stressService,
            MarketFileService fileService
    ) throws IOException {
        this(port, db, market, trading, stressService, fileService,
                new TechnicalAnalysisService(), new CompanyNewsAndEventsService(),
                new GeminiAiService(Path.of("").toAbsolutePath()), new MutualFundService(false), false, null);
    }

    public ApiServer(
            int port,
            DatabaseManager db,
            MarketSimulatorEngine market,
            TradingService trading,
            ConcurrencyStressService stressService,
            MarketFileService fileService,
            TechnicalAnalysisService technicals,
            CompanyNewsAndEventsService newsService,
            GeminiAiService geminiService,
            MutualFundService mutualFundService
    ) throws IOException {
        this(port, db, market, trading, stressService, fileService,
                technicals, newsService, geminiService, mutualFundService, false, null);
    }

    public ApiServer(
            int port,
            DatabaseManager db,
            MarketSimulatorEngine market,
            TradingService trading,
            ConcurrencyStressService stressService,
            MarketFileService fileService,
            TechnicalAnalysisService technicals,
            CompanyNewsAndEventsService newsService,
            GeminiAiService geminiService,
            MutualFundService mutualFundService,
            boolean requireAuth,
            AppConfig config
    ) throws IOException {
        this.db = db;
        this.market = market;
        this.trading = trading;
        this.stressService = stressService;
        this.fileService = fileService;
        this.technicals = technicals;
        this.newsService = newsService;
        this.geminiService = geminiService;
        this.mutualFundService = mutualFundService;
        this.requireAuth = requireAuth;
        this.httpsEnabled = config != null && config.httpsEnabled() && !config.keystorePath().isBlank();

        this.mapper = new ObjectMapper();
        this.mapper.registerModule(new JavaTimeModule());
        this.mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        if (this.httpsEnabled) {
            try {
                char[] pass = config.keystorePassword().toCharArray();
                KeyStore ks = KeyStore.getInstance("PKCS12");
                try (InputStream is = Files.newInputStream(Path.of(config.keystorePath()))) {
                    ks.load(is, pass);
                }
                KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(ks, pass);
                SSLContext ssl = SSLContext.getInstance("TLS");
                ssl.init(kmf.getKeyManagers(), null, null);
                HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress(port), 0);
                httpsServer.setHttpsConfigurator(new HttpsConfigurator(ssl));
                this.server = httpsServer;
            } catch (Exception ex) {
                throw new IOException("Failed initializing HTTPS keystore: " + ex.getMessage(), ex);
            }
        } else {
            this.server = HttpServer.create(new InetSocketAddress(port), 0);
        }

        this.server.setExecutor(Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("http-vt-", 1).factory()
        ));

        registerRoutes();
        hookRealtimeStreams();
    }

    private void hookRealtimeStreams() {
        market.addListener((stocks, newsEvent) -> {
            try {
                Map<String, Object> payload = buildMarketSnapshotPayload(stocks, newsEvent);
                sseBroadcaster.broadcast("market-tick", mapper.writeValueAsString(payload));
                if (newsEvent != null) {
                    sseBroadcaster.broadcast("market-news", mapper.writeValueAsString(newsEvent));
                }
            } catch (Exception ignored) {
            }
        });

        trading.addTradeListener(tx -> {
            try {
                sseBroadcaster.broadcast("trade-executed", mapper.writeValueAsString(tx));
            } catch (Exception ignored) {
            }
        });

        trading.addAlertListener(alert -> {
            try {
                sseBroadcaster.broadcast("price-alert", mapper.writeValueAsString(alert));
            } catch (Exception ignored) {
            }
        });

        sseKeepalive.scheduleAtFixedRate(sseBroadcaster::sendKeepalive, 15, 15, TimeUnit.SECONDS);
    }

    private void registerRoutes() {
        server.createContext("/api/", this::handleApiDispatch);
        server.createContext("/", this::handleStaticFrontend);
    }

    public void start() {
        server.start();
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    private void handleApiDispatch(HttpExchange exchange) throws IOException {
        addCorsHeaders(exchange.getResponseHeaders());
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }

        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod().toUpperCase();
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());

        try {
            if ("GET".equals(method) && "/api/stream".equals(path)) {
                String initJson = mapper.writeValueAsString(buildMarketSnapshotPayload(market.getAllSnapshots(), null));
                sseBroadcaster.register(exchange, "market-tick", initJson);
                return;
            }

            if ("GET".equals(method) && "/api/health".equals(path)) {
                Map<String, Object> health = new LinkedHashMap<>();
                health.put("status", "UP");
                health.put("uptimeMs", System.currentTimeMillis() - startedAtMs);
                health.put("activeLocks", trading.getActiveLockCount());
                health.put("sseClients", sseBroadcaster.clientCount());
                health.put("marketRunning", market.isRunning());
                health.put("feedMode", market.getFeedMode().name());
                health.put("geminiConfigured", geminiService.isConfigured());
                health.put("tickCount", market.getTickCounter());
                health.put("authRequired", requireAuth);
                health.put("httpsEnabled", httpsEnabled);
                health.put("dataProvider", market.getDataProviderHealth());
                health.put("database", db.inspectDiagnostics());
                sendJson(exchange, 200, health);
                return;
            }

            if ("GET".equals(method) && "/api/market/snapshot".equals(path)) {
                sendJson(exchange, 200, buildMarketSnapshotPayload(market.getAllSnapshots(), null));
                return;
            }

            if ("GET".equals(method) && "/api/market/overview".equals(path)) {
                sendJson(exchange, 200, market.getMarketOverview());
                return;
            }

            if ("GET".equals(method) && "/api/market/screener".equals(path)) {
                String sector = query.getOrDefault("sector", "ALL");
                Double maxPe = parseDoubleOrNull(query.get("maxPe"));
                Double minRoe = parseDoubleOrNull(query.get("minRoe"));
                Double minDiv = parseDoubleOrNull(query.get("minDivYield"));
                String sortBy = query.getOrDefault("sortBy", "symbol");
                sendJson(exchange, 200, market.screenStocks(sector, maxPe, minRoe, minDiv, sortBy));
                return;
            }

            if ("GET".equals(method) && "/api/market/corporate-actions".equals(path)) {
                sendJson(exchange, 200, trading.listCorporateActions());
                return;
            }

            if ("GET".equals(method) && "/api/market/holidays".equals(path)) {
                sendJson(exchange, 200, trading.getMarketConfigDao().listHolidays());
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/market/corporate-actions/\\d+/apply$")) {
                if (requireAuth) {
                    requireUserAccess(exchange, query, 0L);
                }
                long actionId = Long.parseLong(path.split("/")[4]);
                sendJson(exchange, 200, trading.applyCorporateAction(actionId));
                return;
            }

            if ("GET".equals(method) && "/api/market/search".equals(path)) {
                String q = query.getOrDefault("q", "");
                sendJson(exchange, 200, market.searchStocks(q));
                return;
            }

            if ("POST".equals(method) && "/api/market/track".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                String symbol = textOrNull(body, "symbol");
                if (symbol == null || symbol.isBlank()) {
                    throw new InvalidOrderException("Stock symbol is required");
                }
                StockSnapshot tracked = market.trackOrLoadStock(symbol);
                sendJson(exchange, 200, tracked);
                return;
            }

            if ("GET".equals(method) && path.startsWith("/api/market/stocks/")) {
                String symbol = URLDecoder.decode(
                        path.substring("/api/market/stocks/".length()), StandardCharsets.UTF_8);
                String range = query.getOrDefault("range", "1D");
                Stock stock = market.getStock(symbol);
                List<PriceTick> history = market.getChartHistory(symbol, range);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("stock", stock.snapshot());
                resp.put("range", range.toUpperCase());
                resp.put("history", history);
                sendJson(exchange, 200, resp);
                return;
            }

            if ("GET".equals(method) && path.startsWith("/api/market/insights/")) {
                String symbol = URLDecoder.decode(
                        path.substring("/api/market/insights/".length()), StandardCharsets.UTF_8);
                boolean includeAi = !"false".equalsIgnoreCase(query.getOrDefault("ai", "true"));
                long aiUserId = parseLongQuery(query, "userId", 0L);
                Stock stock = market.getStock(symbol);
                StockSnapshot snap = stock.snapshot();

                CompletableFuture<List<PriceTick>> dailyFuture = CompletableFuture.supplyAsync(() -> {
                    try {
                        List<PriceTick> mTicks = market.getChartHistory(symbol, "1M");
                        return mTicks.size() >= 15 ? mTicks : market.getChartHistory(symbol, "1D");
                    } catch (Exception e) {
                        return stock.getPriceHistorySnapshot();
                    }
                });
                CompletableFuture<List<CompanyNewsItem>> newsFuture = CompletableFuture.supplyAsync(
                        () -> newsService.fetchNewsForCompany(snap.symbol(), snap.companyName()));

                List<PriceTick> analysisTicks = dailyFuture.join();
                TechnicalIndicators tech = technicals.analyze(snap.symbol(), snap.currentPrice(), analysisTicks);
                List<CompanyNewsItem> companyNews = newsFuture.join();
                GeminiAiService.StockAiInsights aiInsights = includeAi
                        ? geminiService.analyzeStock(snap, tech, companyNews, aiUserId)
                        : null;

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("stock", snap);
                resp.put("technicals", tech);
                resp.put("news", companyNews);
                resp.put("educationalDisclaimer", GeminiAiService.EDUCATIONAL_DISCLAIMER);
                if (aiInsights != null) {
                    resp.put("aiInsights", aiInsights);
                }
                sendJson(exchange, 200, resp);
                return;
            }

            if ("POST".equals(method) && "/api/market/control".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                MarketNewsEvent triggeredNews = null;
                if (body.has("running") && !body.get("running").isNull()) {
                    market.setRunning(body.get("running").asBoolean());
                }
                if (body.has("feedMode") && !body.get("feedMode").isNull()) {
                    market.setFeedMode(MarketFeedMode.valueOf(body.get("feedMode").asText().trim().toUpperCase()));
                }
                if (body.has("tickIntervalMs") && !body.get("tickIntervalMs").isNull()) {
                    market.setTickIntervalMs(body.get("tickIntervalMs").asLong());
                }
                if (body.has("volatilityMultiplier") && !body.get("volatilityMultiplier").isNull()) {
                    market.setVolatilityMultiplier(body.get("volatilityMultiplier").asDouble());
                }
                if (body.has("action")) {
                    String action = body.get("action").asText("");
                    if ("NEWS_SHOCK".equalsIgnoreCase(action)) {
                        String sym = body.has("symbol") && !body.get("symbol").isNull()
                                ? body.get("symbol").asText(null) : null;
                        triggeredNews = market.triggerNewsShock(sym);
                    } else if ("STEP_TICK".equalsIgnoreCase(action)) {
                        market.stepMarketTick(null);
                    } else if ("REFRESH_LIVE".equalsIgnoreCase(action)) {
                        market.refreshLiveMarketBatch();
                    }
                }
                sendJson(exchange, 200, buildMarketSnapshotPayload(market.getAllSnapshots(), triggeredNews));
                return;
            }

            if ("POST".equals(method) && "/api/auth/otp".equals(path)) {
                enforceIpAuthRateLimit(exchange);
                JsonNode body = readJsonBody(exchange);
                String targetPhone = textOrNull(body, "targetPhone");
                String usernameTarget = textOrNull(body, "username");
                String purpose = body.has("purpose") ? body.get("purpose").asText("GENERAL") : "GENERAL";
                long otpUserId = body.has("userId") && !body.get("userId").isNull() ? body.get("userId").asLong(0L) : 0L;
                if (otpUserId > 0) {
                    requireUserAccess(exchange, query, otpUserId);
                    sendJson(exchange, 200, trading.requestOtpForUser(otpUserId, purpose));
                } else if (usernameTarget != null && !usernameTarget.isBlank()) {
                    sendJson(exchange, 200, trading.requestOtpForUsername(usernameTarget, purpose));
                } else {
                    sendJson(exchange, 200, trading.requestOtp(targetPhone, purpose));
                }
                return;
            }

            if ("GET".equals(method) && "/api/users".equals(path)) {
                sendJson(exchange, 200, trading.listUsers());
                return;
            }

            if ("POST".equals(method) && "/api/users".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                String username = textOrNull(body, "username");
                String displayName = textOrNull(body, "displayName");
                String panNumber = textOrNull(body, "panNumber");
                String phone = textOrNull(body, "phone");
                String email = textOrNull(body, "email");
                boolean consentGiven = !body.has("consentGiven") || body.get("consentGiven").asBoolean(true);
                String password = body.has("password") && !body.get("password").isNull()
                        ? textOrNull(body, "password")
                        : textOrNull(body, "pin");
                String otpChallengeId = textOrNull(body, "otpChallengeId");
                String otpCode = textOrNull(body, "otpCode");
                BigDecimal initialCash = body.has("initialCash") && !body.get("initialCash").isNull()
                        && !body.get("initialCash").asText("").isBlank()
                        ? new BigDecimal(body.get("initialCash").asText())
                        : new BigDecimal("100000.00");
                TradingService.AuthSession session = trading.createUserWithOptions(
                        username, displayName, panNumber, phone, email, password, consentGiven,
                        initialCash, otpChallengeId, otpCode);
                sendJson(exchange, 201, buildAuthResponse(session));
                return;
            }

            if ("POST".equals(method) && "/api/users/login".equals(path)) {
                enforceIpAuthRateLimit(exchange);
                JsonNode body = readJsonBody(exchange);
                String username = textOrNull(body, "username");
                String password = body.has("password") && !body.get("password").isNull()
                        ? textOrNull(body, "password")
                        : textOrNull(body, "pin");
                TradingService.AuthSession session = trading.loginUserWithSession(username, password);
                sendJson(exchange, 200, buildAuthResponse(session));
                return;
            }

            if ("POST".equals(method) && "/api/users/forgot-password".equals(path)) {
                enforceIpAuthRateLimit(exchange);
                JsonNode body = readJsonBody(exchange);
                String username = textOrNull(body, "username");
                String otpChallengeId = textOrNull(body, "otpChallengeId");
                String otpCode = textOrNull(body, "otpCode");
                String newPassword = textOrNull(body, "newPassword");
                sendJson(exchange, 200, trading.forgotPasswordWithOtp(username, otpChallengeId, otpCode, newPassword));
                return;
            }

            if ("POST".equals(method) && "/api/users/logout".equals(path)) {
                trading.logoutSession(extractBearerToken(exchange, query));
                sendJson(exchange, 200, Map.of("loggedOut", true));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/users/\\d+/change-password$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                JsonNode body = readJsonBody(exchange);
                String cur = textOrNull(body, "currentPassword");
                String next = textOrNull(body, "newPassword");
                TradingService.AuthSession refreshed = trading.changePassword(userId, cur, next);
                sendJson(exchange, 200, buildAuthResponse(refreshed));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/users/\\d+/logout-all$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                int revoked = trading.logoutAllDevices(userId);
                sendJson(exchange, 200, Map.of("revokedSessions", revoked));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/users/\\d+/export-data$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                Map<String, Object> bundle = trading.exportUserPersonalData(userId);
                Headers h = exchange.getResponseHeaders();
                h.set("Content-Disposition", "attachment; filename=\"apexgroww-dpdp-export-" + userId + ".json\"");
                sendJson(exchange, 200, bundle);
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/users/\\d+$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                JsonNode body = readJsonBody(exchange);
                String password = textOrNull(body, "password");
                trading.deleteUserAccount(userId, password);
                sendJson(exchange, 200, Map.of("deleted", true, "userId", userId));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/users/\\d+/notifications$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                int limit = (int) parseLongQuery(query, "limit", 30L);
                sendJson(exchange, 200, trading.getAlertNotifications(userId, limit));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/users/\\d+/push-subscribe$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                JsonNode body = readJsonBody(exchange);
                trading.registerPushSubscription(userId, textOrNull(body, "endpoint"));
                sendJson(exchange, 200, Map.of("subscribed", true));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/users/\\d+/deposit$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                JsonNode body = readJsonBody(exchange);
                if (!body.has("amount") || body.get("amount").isNull()) {
                    throw new InvalidOrderException("Deposit amount is required");
                }
                BigDecimal amount = new BigDecimal(body.get("amount").asText());
                sendJson(exchange, 200, trading.depositCash(userId, amount));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/users/\\d+/withdraw$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                JsonNode body = readJsonBody(exchange);
                BigDecimal amount = new BigDecimal(body.path("amount").asText("0"));
                String challengeId = textOrNull(body, "otpChallengeId");
                String code = textOrNull(body, "otpCode");
                sendJson(exchange, 200, trading.withdrawCash(userId, amount, challengeId, code));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/users/\\d+/audit$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                int limit = (int) parseLongQuery(query, "limit", 50L);
                sendJson(exchange, 200, trading.getSecurityAuditLog(userId, limit));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/portfolio/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/portfolio/".length()));
                requireUserAccess(exchange, query, userId);
                PortfolioSummary summary = trading.getPortfolioSummary(userId);
                sendJson(exchange, 200, summary);
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/portfolio/\\d+/chart$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                String range = query.getOrDefault("range", "1M");
                sendJson(exchange, 200, trading.getPortfolioInvestmentHistory(userId, range));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/portfolio/\\d+/tax-pnl$")) {
                long userId = Long.parseLong(path.split("/")[3]);
                requireUserAccess(exchange, query, userId);
                String fy = query.getOrDefault("fy", "CURRENT");
                TaxPnlReport report = trading.getTaxPnlReport(userId, fy);
                sendJson(exchange, 200, report);
                return;
            }

            if ("POST".equals(method) && "/api/orders/preview-charges".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                OrderSide side = OrderSide.valueOf(body.path("side").asText("BUY").trim().toUpperCase());
                ProductType prod = ProductType.valueOf(body.path("productType").asText("CNC").trim().toUpperCase());
                String symbol = textOrNull(body, "symbol");
                int qty = body.path("quantity").asInt(1);
                BigDecimal price = body.has("price") && !body.get("price").isNull()
                        && !body.get("price").asText("").isBlank()
                        ? new BigDecimal(body.get("price").asText())
                        : null;
                sendJson(exchange, 200, trading.previewCharges(side, prod, symbol, price, qty));
                return;
            }

            if ("POST".equals(method) && "/api/orders".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                TradeRequest req = parseTradeRequest(body);
                requireUserAccess(exchange, query, req.userId());
                TransactionRecord result = trading.submitOrder(req);
                sendJson(exchange, 201, result);
                return;
            }

            if ("PUT".equals(method) && path.matches("^/api/orders/\\d+$")) {
                long orderId = Long.parseLong(path.substring("/api/orders/".length()));
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(-1L);
                requireUserAccess(exchange, query, userId);
                Integer newQty = body.has("quantity") && !body.get("quantity").isNull()
                        ? body.get("quantity").asInt() : null;
                BigDecimal newLimit = body.has("limitPrice") && !body.get("limitPrice").isNull()
                        && !body.get("limitPrice").asText("").isBlank()
                        ? new BigDecimal(body.get("limitPrice").asText()) : null;
                sendJson(exchange, 200, trading.modifyPendingOrder(orderId, userId, newQty, newLimit));
                return;
            }

            if ("POST".equals(method) && "/api/orders/execute-amo".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.has("userId") ? body.get("userId").asLong(1L) : 1L;
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.executeQueuedAmoOrders(userId));
                return;
            }

            if ("POST".equals(method) && "/api/orders/square-off-mis".equals(path)) {
                sendJson(exchange, 200, trading.squareOffOpenMisPositions());
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/orders/\\d+$")) {
                long orderId = Long.parseLong(path.substring("/api/orders/".length()));
                long userId = parseLongQuery(query, "userId", -1L);
                if (userId <= 0) {
                    throw new InvalidOrderException("userId query parameter is required");
                }
                requireUserAccess(exchange, query, userId);
                TransactionRecord cancelled = trading.cancelPendingOrder(orderId, userId);
                sendJson(exchange, 200, cancelled);
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/transactions/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/transactions/".length()));
                requireUserAccess(exchange, query, userId);
                String symbol = query.getOrDefault("symbol", "ALL");
                String status = query.getOrDefault("status", "ALL");
                int limit = (int) parseLongQuery(query, "limit", 150L);
                sendJson(exchange, 200, trading.getTransactions(userId, symbol, status, limit));
                return;
            }

            // ==================== Watchlists ====================

            if ("GET".equals(method) && path.matches("^/api/watchlists/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/watchlists/".length()));
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.getWatchlists(userId));
                return;
            }

            if ("POST".equals(method) && "/api/watchlists".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String name = textOrNull(body, "name");
                sendJson(exchange, 201, trading.createWatchlist(userId, name));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/watchlists/\\d+$")) {
                long watchlistId = Long.parseLong(path.substring("/api/watchlists/".length()));
                long userId = parseLongQuery(query, "userId", 0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.deleteWatchlist(watchlistId, userId));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/watchlists/\\d+/items$")) {
                long watchlistId = Long.parseLong(path.split("/")[3]);
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String symbol = textOrNull(body, "symbol");
                sendJson(exchange, 200, trading.addToWatchlist(watchlistId, userId, symbol));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/watchlists/\\d+/items$")) {
                long watchlistId = Long.parseLong(path.split("/")[3]);
                long userId = parseLongQuery(query, "userId", 0L);
                requireUserAccess(exchange, query, userId);
                String symbol = query.getOrDefault("symbol", "");
                sendJson(exchange, 200, trading.removeFromWatchlist(watchlistId, userId, symbol));
                return;
            }

            // ==================== Mutual Funds & SIPs ====================

            if ("GET".equals(method) && "/api/mf/catalog".equals(path)) {
                sendJson(exchange, 200, mutualFundService.getCuratedCatalog());
                return;
            }

            if ("GET".equals(method) && "/api/mf/search".equals(path)) {
                String q = query.getOrDefault("q", "");
                sendJson(exchange, 200, mutualFundService.searchFunds(q));
                return;
            }

            if ("GET".equals(method) && path.startsWith("/api/mf/scheme/")) {
                String code = path.substring("/api/mf/scheme/".length());
                var fund = mutualFundService.getFundDetail(code)
                        .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme not found: " + code));
                sendJson(exchange, 200, fund);
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/mf/portfolio/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/mf/portfolio/".length()));
                requireUserAccess(exchange, query, userId);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("holdings", trading.getMutualFundHoldings(userId));
                resp.put("sips", trading.getSipPlans(userId));
                sendJson(exchange, 200, resp);
                return;
            }

            if ("POST".equals(method) && "/api/mf/invest".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String schemeCode = textOrNull(body, "schemeCode");
                BigDecimal amount = new BigDecimal(body.path("amount").asText("0"));
                sendJson(exchange, 201, trading.investMutualFundLumpsum(userId, schemeCode, amount));
                return;
            }

            if ("POST".equals(method) && "/api/mf/redeem".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String schemeCode = textOrNull(body, "schemeCode");
                BigDecimal units = new BigDecimal(body.path("units").asText("0"));
                sendJson(exchange, 200, trading.redeemMutualFund(userId, schemeCode, units));
                return;
            }

            if ("POST".equals(method) && "/api/mf/sip".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String schemeCode = textOrNull(body, "schemeCode");
                BigDecimal monthlyAmount = new BigDecimal(body.path("monthlyAmount").asText("0"));
                int sipDay = body.path("sipDay").asInt(5);
                boolean executeFirstNow = body.path("executeFirstNow").asBoolean(true);
                sendJson(exchange, 201, trading.createSipPlan(userId, schemeCode, monthlyAmount, sipDay, executeFirstNow));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/mf/sip/\\d+/execute$")) {
                long sipId = Long.parseLong(path.split("/")[4]);
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.executeSipInstallment(sipId, userId));
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/mf/sip/\\d+/status$")) {
                long sipId = Long.parseLong(path.split("/")[4]);
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String status = textOrNull(body, "status");
                sendJson(exchange, 200, trading.updateSipStatus(sipId, userId, status));
                return;
            }

            // ==================== Price Alerts, External Broker Portfolio & Goals ====================

            if ("GET".equals(method) && path.matches("^/api/alerts/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/alerts/".length()));
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.getPriceAlerts(userId));
                return;
            }

            if ("POST".equals(method) && "/api/alerts".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String symbol = textOrNull(body, "symbol");
                String cond = body.path("conditionType").asText("ABOVE");
                BigDecimal target = new BigDecimal(body.path("targetValue").asText("0"));
                sendJson(exchange, 201, trading.createPriceAlert(userId, symbol, cond, target));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/alerts/\\d+$")) {
                long alertId = Long.parseLong(path.substring("/api/alerts/".length()));
                long userId = parseLongQuery(query, "userId", 0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.deletePriceAlert(alertId, userId));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/external/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/external/".length()));
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.getExternalHoldings(userId));
                return;
            }

            if ("POST".equals(method) && "/api/external".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String symbol = textOrNull(body, "symbol");
                String broker = textOrNull(body, "brokerName");
                int qty = body.path("quantity").asInt(0);
                BigDecimal avg = new BigDecimal(body.path("avgBuyPrice").asText("0"));
                String buyDate = textOrNull(body, "buyDate");
                sendJson(exchange, 201, trading.addExternalHolding(userId, symbol, broker, qty, avg, buyDate));
                return;
            }

            if ("POST".equals(method) && "/api/external/import-csv".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String csv = textOrNull(body, "csvContent");
                String broker = textOrNull(body, "brokerName");
                sendJson(exchange, 201, trading.importExternalHoldingsCsv(userId, csv, broker));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/external/\\d+$")) {
                long holdingId = Long.parseLong(path.substring("/api/external/".length()));
                long userId = parseLongQuery(query, "userId", 0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.deleteExternalHolding(holdingId, userId));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/goals/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/goals/".length()));
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.getFinancialGoals(userId));
                return;
            }

            if ("POST".equals(method) && "/api/goals".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                String name = textOrNull(body, "goalName");
                String cat = textOrNull(body, "category");
                BigDecimal targetAmt = new BigDecimal(body.path("targetAmount").asText("0"));
                int years = body.path("targetYears").asInt(5);
                double retPct = body.path("expectedReturnPct").asDouble(12.0);
                BigDecimal saved = new BigDecimal(body.path("currentSaved").asText("0"));
                sendJson(exchange, 201, trading.createFinancialGoal(userId, name, cat, targetAmt, years, retPct, saved));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/goals/\\d+$")) {
                long goalId = Long.parseLong(path.substring("/api/goals/".length()));
                long userId = parseLongQuery(query, "userId", 0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.deleteFinancialGoal(goalId, userId));
                return;
            }

            // ==================== Gemini AI Portfolio Advisor ====================

            if ("GET".equals(method) && "/api/ai/status".equals(path)) {
                sendJson(exchange, 200, Map.of(
                        "configured", geminiService.isConfigured(),
                        "activeModel", geminiService.getActiveModelLabel(),
                        "rateLimitPerMinute", geminiService.getRateLimitPerMinute(),
                        "educationalDisclaimer", GeminiAiService.EDUCATIONAL_DISCLAIMER
                ));
                return;
            }

            if ("POST".equals(method) && "/api/ai/config".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                String key = textOrNull(body, "apiKey");
                geminiService.setRuntimeApiKey(key);
                sendJson(exchange, 200, Map.of(
                        "configured", geminiService.isConfigured(),
                        "activeModel", geminiService.getActiveModelLabel()
                ));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/ai/portfolio/\\d+$")) {
                long userId = Long.parseLong(path.substring("/api/ai/portfolio/".length()));
                requireUserAccess(exchange, query, userId);
                PortfolioSummary summary = trading.getPortfolioSummary(userId);
                List<MutualFundHolding> mfHoldings = trading.getMutualFundHoldings(userId);
                sendJson(exchange, 200, geminiService.analyzePortfolio(summary, mfHoldings));
                return;
            }

            if ("GET".equals(method) && path.startsWith("/api/ai/mf/")) {
                String code = path.substring("/api/ai/mf/".length());
                var fund = mutualFundService.getFundDetail(code)
                        .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme not found: " + code));
                sendJson(exchange, 200, geminiService.analyzeMutualFund(fund));
                return;
            }

            if ("POST".equals(method) && "/api/ai/ask".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                if (userId > 0) {
                    requireUserAccess(exchange, query, userId);
                }
                String symbol = textOrNull(body, "symbol");
                String question = textOrNull(body, "question");

                PortfolioSummary summary = userId > 0 ? trading.getPortfolioSummary(userId) : null;
                List<MutualFundHolding> mfHoldings = userId > 0 ? trading.getMutualFundHoldings(userId) : List.of();
                StockSnapshot snap = null;
                TechnicalIndicators tech = null;
                List<CompanyNewsItem> news = List.of();
                if (symbol != null && !symbol.isBlank()) {
                    Stock st = market.getStock(symbol);
                    snap = st.snapshot();
                    List<PriceTick> hist = market.getChartHistory(symbol, "1M");
                    tech = technicals.analyze(snap.symbol(), snap.currentPrice(), hist);
                    news = newsService.fetchNewsForCompany(snap.symbol(), snap.companyName());
                }
                sendJson(exchange, 200, geminiService.askCopilot(question, snap, tech, summary, mfHoldings, news, userId));
                return;
            }

            // ==================== Concurrency & File Statements ====================

            if ("POST".equals(method) && "/api/concurrency/stress-test".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                List<String> symbols = new ArrayList<>();
                if (body.has("symbols") && body.get("symbols").isArray()) {
                    for (JsonNode n : body.get("symbols")) {
                        symbols.add(n.asText());
                    }
                }
                if (body.path("multiUser").asBoolean(false) || body.has("userIds")) {
                    List<Long> userIds = new ArrayList<>();
                    if (body.has("userIds") && body.get("userIds").isArray()) {
                        for (JsonNode n : body.get("userIds")) {
                            userIds.add(n.asLong());
                        }
                    } else {
                        for (var u : trading.listUsers()) {
                            userIds.add(u.id());
                        }
                    }
                    int threadsPerUser = body.has("threadsPerUser") ? body.get("threadsPerUser").asInt(4) : 4;
                    int ordersPerThread = body.has("ordersPerThread") ? body.get("ordersPerThread").asInt(6) : 6;
                    sendJson(exchange, 200, stressService.runMultiUserLoadTest(userIds, threadsPerUser, ordersPerThread, symbols));
                    return;
                }
                long userId = body.has("userId") ? body.get("userId").asLong(1L) : 1L;
                int threadCount = body.has("threadCount") ? body.get("threadCount").asInt(12) : 12;
                int ordersPerThread = body.has("ordersPerThread") ? body.get("ordersPerThread").asInt(10) : 10;
                ConcurrencyReport report = stressService.runStressTest(userId, threadCount, ordersPerThread, symbols);
                sendJson(exchange, 200, report);
                return;
            }

            if ("POST".equals(method) && "/api/system/backup".equals(path)) {
                Path backup = db.triggerBackup(fileService.getSeedFile().getParent().resolve("backups"));
                sendJson(exchange, 200, Map.of("backupPath", backup != null ? backup.toString() : "PostgreSQL managed backups"));
                return;
            }

            if ("GET".equals(method) && path.matches("^/api/files/contract-note/\\d+$")) {
                long txId = Long.parseLong(path.substring("/api/files/contract-note/".length()));
                TransactionRecord tx = trading.getTransactionById(txId)
                        .orElseThrow(() -> new InvalidOrderException("Transaction #" + txId + " not found"));
                requireUserAccess(exchange, query, tx.userId());
                UserAccount.UserAccountSnapshot user = trading.getOrLoadUser(tx.userId()).snapshot();
                MarketFileService.ExportResult result = fileService.exportContractNotePdf(user, tx);
                streamExportResult(exchange, result);
                return;
            }

            if ("GET".equals(method) && "/api/files/tax-pnl".equals(path)) {
                long userId = parseLongQuery(query, "userId", 1L);
                requireUserAccess(exchange, query, userId);
                String fy = query.getOrDefault("fy", "CURRENT");
                PortfolioSummary summary = trading.getPortfolioSummary(userId);
                TaxPnlReport report = trading.getTaxPnlReport(userId, fy);
                MarketFileService.ExportResult result = fileService.exportTaxPnlPdf(summary, report);
                streamExportResult(exchange, result);
                return;
            }

            if ("GET".equals(method) && ("/api/files/statement".equals(path) || "/api/files/export".equals(path))) {
                long userId = parseLongQuery(query, "userId", 1L);
                requireUserAccess(exchange, query, userId);
                String format = query.getOrDefault("format", "pdf").toLowerCase();
                String periodType = query.getOrDefault("period", "all");
                Integer year = parseIntOrNull(query.get("year"));
                Integer month = parseIntOrNull(query.get("month"));
                MarketFileService.StatementPeriod period =
                        MarketFileService.StatementPeriod.of(periodType, year, month);

                PortfolioSummary summary = trading.getPortfolioSummary(userId);
                List<TransactionRecord> txs = trading.getTransactions(userId, "ALL", "ALL", 500);
                MarketFileService.ExportResult result = switch (format) {
                    case "pdf" -> fileService.exportStatementPdf(summary, txs, period);
                    case "xlsx", "excel" -> fileService.exportStatementExcel(summary, txs, period);
                    case "json" -> fileService.exportPortfolioJson(summary, txs, period);
                    default -> fileService.exportPortfolioCsv(summary, txs, period);
                };
                streamExportResult(exchange, result);
                return;
            }

            if ("POST".equals(method) && "/api/files/import-stocks".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                String csv = textOrNull(body, "csvContent");
                List<StockSnapshot> imported = market.importStocksFromCsv(csv);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("importedCount", imported.size());
                resp.put("stocks", imported);
                sendJson(exchange, 200, resp);
                return;
            }

            if ("GET".equals(method) && "/api/files/audit-log".equals(path)) {
                int lines = (int) parseLongQuery(query, "lines", 100L);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("filePath", fileService.getAuditLogFile().toString());
                resp.put("seedFilePath", fileService.getSeedFile().toString());
                resp.put("exportsDir", fileService.getExportsDir().toString());
                resp.put("lines", fileService.readRecentAuditLines(lines));
                sendJson(exchange, 200, resp);
                return;
            }

            // ==================== Admin RBAC Console Endpoints ====================

            if ("POST".equals(method) && "/api/admin/activate".equals(path)) {
                JsonNode body = readJsonBody(exchange);
                long userId = body.path("userId").asLong(0L);
                requireUserAccess(exchange, query, userId);
                sendJson(exchange, 200, trading.activateAdminRole(userId, textOrNull(body, "inviteCode")));
                return;
            }

            if ("GET".equals(method) && "/api/admin/overview".equals(path)) {
                requireAdminAccess(exchange, query);
                sendJson(exchange, 200, trading.adminGetOverview());
                return;
            }

            if ("POST".equals(method) && path.matches("^/api/admin/users/\\d+/unlock$")) {
                long adminId = requireAdminAccess(exchange, query);
                long targetId = Long.parseLong(path.split("/")[4]);
                sendJson(exchange, 200, trading.adminUnlockUser(adminId, targetId));
                return;
            }

            if ("POST".equals(method) && "/api/admin/corporate-actions".equals(path)) {
                long adminId = requireAdminAccess(exchange, query);
                JsonNode body = readJsonBody(exchange);
                if (body.has("csvContent") && !body.get("csvContent").asText("").isBlank()) {
                    sendJson(exchange, 201, trading.adminImportCorporateActionsCsv(adminId, body.get("csvContent").asText()));
                    return;
                }
                BigDecimal ratio = new BigDecimal(body.path("ratioOrAmount").asText("0"));
                sendJson(exchange, 201, trading.adminCreateCorporateAction(
                        adminId, textOrNull(body, "symbol"), textOrNull(body, "actionType"),
                        ratio, textOrNull(body, "exDate"), textOrNull(body, "description")));
                return;
            }

            if ("POST".equals(method) && "/api/admin/schedulers/run".equals(path)) {
                requireAdminAccess(exchange, query);
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("sipsExecuted", trading.processDueSips().size());
                summary.put("dayOrdersExpired", trading.expireDayOrders().size());
                summary.put("corporateActionsApplied", trading.processDueCorporateActions().size());
                summary.put("misSquaredOff", trading.squareOffOpenMisPositions().size());
                sendJson(exchange, 200, summary);
                return;
            }

            if ("POST".equals(method) && "/api/admin/rules".equals(path)) {
                long adminId = requireAdminAccess(exchange, query);
                JsonNode b = readJsonBody(exchange);
                MarketRulesConfig def = MarketRulesConfig.defaults();
                MarketRulesConfig cfg = new MarketRulesConfig(
                        0L,
                        b.has("effectiveFrom") && !b.get("effectiveFrom").asText("").isBlank()
                                ? b.get("effectiveFrom").asText().trim()
                                : java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString(),
                        decOrDefault(b, "cncBrokerageRate", def.cncBrokerageRate()),
                        decOrDefault(b, "misBrokerageRate", def.misBrokerageRate()),
                        decOrDefault(b, "misBrokerageCap", def.misBrokerageCap()),
                        decOrDefault(b, "sttDeliveryRate", def.sttDeliveryRate()),
                        decOrDefault(b, "sttIntradaySellRate", def.sttIntradaySellRate()),
                        decOrDefault(b, "exchangeTxnNseRate", def.exchangeTxnNseRate()),
                        decOrDefault(b, "exchangeTxnBseRate", def.exchangeTxnBseRate()),
                        decOrDefault(b, "sebiTurnoverRate", def.sebiTurnoverRate()),
                        decOrDefault(b, "stampDutyCncBuyRate", def.stampDutyCncBuyRate()),
                        decOrDefault(b, "stampDutyMisBuyRate", def.stampDutyMisBuyRate()),
                        decOrDefault(b, "gstRate", def.gstRate()),
                        decOrDefault(b, "dpChargeCncSell", def.dpChargeCncSell()),
                        decOrDefault(b, "stcgTaxRate", def.stcgTaxRate()),
                        decOrDefault(b, "ltcgTaxRate", def.ltcgTaxRate()),
                        decOrDefault(b, "ltcgExemption", def.ltcgExemption()),
                        decOrDefault(b, "circuitLimitPct", def.circuitLimitPct()),
                        decOrDefault(b, "tickSize", def.tickSize())
                );
                sendJson(exchange, 201, trading.adminSaveMarketRules(adminId, cfg));
                return;
            }

            if ("POST".equals(method) && "/api/admin/holidays".equals(path)) {
                long adminId = requireAdminAccess(exchange, query);
                JsonNode b = readJsonBody(exchange);
                sendJson(exchange, 200, trading.adminUpsertHoliday(adminId, textOrNull(b, "holidayDate"), textOrNull(b, "description")));
                return;
            }

            if ("DELETE".equals(method) && path.matches("^/api/admin/holidays/[^/]+$")) {
                long adminId = requireAdminAccess(exchange, query);
                String holidayDate = path.substring("/api/admin/holidays/".length());
                sendJson(exchange, 200, trading.adminDeleteHoliday(adminId, holidayDate));
                return;
            }

            sendError(exchange, 404, "NOT_FOUND", "Unknown API route: " + method + " " + path);
        } catch (MarketException me) {
            sendError(exchange, me.getHttpStatus(), me.getErrorCode(), me.getMessage());
        } catch (IllegalArgumentException iae) {
            sendError(exchange, 400, "BAD_REQUEST", iae.getMessage());
        } catch (Exception ex) {
            sendError(exchange, 500, "INTERNAL_ERROR", "Server error: " + ex.getMessage());
        }
    }

    private TradeRequest parseTradeRequest(JsonNode body) throws InvalidOrderException {
        try {
            long userId = body.path("userId").asLong(0L);
            String symbol = textOrNull(body, "symbol");
            String sideStr = textOrNull(body, "side");
            String typeStr = body.has("orderType") && !body.get("orderType").isNull()
                    ? body.get("orderType").asText("MARKET") : "MARKET";
            String prodStr = body.has("productType") && !body.get("productType").isNull()
                    ? body.get("productType").asText("CNC") : "CNC";
            String valStr = body.has("validity") && !body.get("validity").isNull()
                    ? body.get("validity").asText("DAY") : "DAY";
            int quantity = body.path("quantity").asInt(0);
            BigDecimal limitPrice = body.has("limitPrice") && !body.get("limitPrice").isNull()
                    && !body.get("limitPrice").asText("").isBlank()
                    ? new BigDecimal(body.get("limitPrice").asText())
                    : null;

            OrderSide side = OrderSide.valueOf(sideStr != null ? sideStr.trim().toUpperCase() : "");
            OrderType type = OrderType.valueOf(typeStr.trim().toUpperCase());
            ProductType prod = ProductType.valueOf(prodStr.trim().toUpperCase());
            OrderValidity validity = OrderValidity.valueOf(valStr.trim().toUpperCase());
            return new TradeRequest(userId, symbol, side, type, quantity, limitPrice, prod, validity);
        } catch (IllegalArgumentException ex) {
            throw new InvalidOrderException("Invalid order side, type, product, or numeric field: " + ex.getMessage());
        }
    }

    private Map<String, Object> buildAuthResponse(TradingService.AuthSession session) {
        UserAccount.UserAccountSnapshot u = session.user();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("id", u.id());
        resp.put("username", u.username());
        resp.put("displayName", u.displayName());
        resp.put("panNumber", u.panNumber());
        resp.put("phone", u.phone());
        resp.put("email", u.email());
        resp.put("dematId", u.dematId());
        resp.put("role", u.role());
        resp.put("mustChangePassword", u.mustChangePassword());
        resp.put("consentGiven", u.consentGiven());
        resp.put("cashBalance", u.cashBalance());
        resp.put("reservedCash", u.reservedCash());
        resp.put("availableCashBalance", u.availableCashBalance());
        resp.put("createdAt", u.createdAt());
        resp.put("token", session.token());
        resp.put("user", u);
        return resp;
    }

    private void enforceIpAuthRateLimit(HttpExchange exchange) throws MarketException {
        String ip = exchange.getRemoteAddress() != null && exchange.getRemoteAddress().getAddress() != null
                ? exchange.getRemoteAddress().getAddress().getHostAddress()
                : "unknown";
        long now = System.currentTimeMillis();
        long cutoff = now - 60_000L;
        Deque<Long> q = ipAuthRateWindows.computeIfAbsent(ip, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            if (q.size() >= 20) {
                throw new MarketException("RATE_LIMITED", 429,
                        "Too many authentication requests from this IP. Please retry in 60 seconds.");
            }
            q.addLast(now);
        }
    }

    private static BigDecimal decOrDefault(JsonNode b, String field, BigDecimal fallback) {
        if (b != null && b.has(field) && !b.get(field).isNull() && !b.get(field).asText("").isBlank()) {
            return new BigDecimal(b.get(field).asText().trim());
        }
        return fallback;
    }

    private long requireAdminAccess(HttpExchange exchange, Map<String, String> query) throws MarketException {
        String token = extractBearerToken(exchange, query);
        Long authUserId = trading.getSessionManager().validateSession(token)
                .orElseThrow(() -> new MarketException("UNAUTHORIZED", 401, "Valid Bearer session token is required"));
        UserAccount user = trading.getOrLoadUser(authUserId);
        if (!"ADMIN".equalsIgnoreCase(user.getRole())) {
            throw new MarketException("FORBIDDEN", 403, "Administrator role is required for this endpoint");
        }
        return authUserId;
    }

    private String extractBearerToken(HttpExchange exchange, Map<String, String> query) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.toLowerCase().startsWith("bearer ")) {
            return auth.substring(7).trim();
        }
        return query != null ? query.get("token") : null;
    }

    private void requireUserAccess(HttpExchange exchange, Map<String, String> query, long targetUserId)
            throws MarketException {
        if (!requireAuth) {
            return;
        }
        String token = extractBearerToken(exchange, query);
        Long authUserId = trading.getSessionManager().validateSession(token)
                .orElseThrow(() -> new MarketException("UNAUTHORIZED", 401, "Valid Bearer session token is required"));
        if (targetUserId > 0 && authUserId != targetUserId) {
            throw new MarketException("FORBIDDEN", 403, "Access denied for another user's Demat account");
        }
    }

    private static void streamExportResult(HttpExchange exchange, MarketFileService.ExportResult result)
            throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("Content-Type", result.contentType());
        h.set("Content-Disposition", "attachment; filename=\"" + result.fileName() + "\"");
        h.set("X-Saved-File-Path", result.savedPath());
        byte[] bytes = result.bytes();
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Double parseDoubleOrNull(String val) {
        if (val == null || val.isBlank()) return null;
        try {
            return Double.parseDouble(val.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Map<String, Object> buildMarketSnapshotPayload(List<StockSnapshot> stocks, MarketNewsEvent latestNews) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("running", market.isRunning());
        payload.put("feedMode", market.getFeedMode().name());
        payload.put("sessionStatus", market.getExchangeSessionStatus());
        payload.put("tickIntervalMs", market.getTickIntervalMs());
        payload.put("volatilityMultiplier", market.getVolatilityMultiplier());
        payload.put("tickCount", market.getTickCounter());
        payload.put("timestamp", Instant.now());
        payload.put("indices", market.getMarketIndices());
        payload.put("stocks", stocks);
        payload.put("recentNews", market.getRecentNews());
        if (latestNews != null) {
            payload.put("latestNews", latestNews);
        }
        return payload;
    }

    private void handleStaticFrontend(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())
                && !"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }

        String rawPath = exchange.getRequestURI().getPath();
        String relative = ("/".equals(rawPath) || rawPath.isBlank()) ? "index.html" : rawPath.substring(1);
        if (relative.contains("..")) {
            exchange.sendResponseHeaders(403, -1);
            exchange.close();
            return;
        }

        byte[] content = loadStaticAsset(relative);
        String servedName = relative;
        if (content == null && !relative.contains(".")) {
            content = loadStaticAsset("index.html");
            servedName = "index.html";
        }
        if (content == null) {
            byte[] msg = "Frontend bundle not found. Run npm run build in frontend/ or mvn package.".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(404, msg.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(msg);
            }
            return;
        }

        String contentType = resolveMimeType(servedName);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", servedName.startsWith("assets/")
                ? "public, max-age=31536000, immutable"
                : "no-cache");
        exchange.sendResponseHeaders(200, "HEAD".equalsIgnoreCase(exchange.getRequestMethod()) ? -1 : content.length);
        if (!"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(content);
            }
        } else {
            exchange.close();
        }
    }

    private static byte[] loadStaticAsset(String relativePath) throws IOException {
        try (InputStream in = ApiServer.class.getResourceAsStream("/public/" + relativePath)) {
            if (in != null) {
                return in.readAllBytes();
            }
        }
        Path devPath = Path.of("frontend", "dist", relativePath).normalize();
        if (Files.isRegularFile(devPath)) {
            return Files.readAllBytes(devPath);
        }
        return null;
    }

    private static String resolveMimeType(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot >= 0) {
            String ext = filename.substring(dot).toLowerCase();
            return MIME_TYPES.getOrDefault(ext, "application/octet-stream");
        }
        return "application/octet-stream";
    }

    private JsonNode readJsonBody(HttpExchange exchange) throws IOException, InvalidOrderException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(bytes);
        } catch (IOException ex) {
            throw new InvalidOrderException("Malformed JSON request body");
        }
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] json = mapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, json.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(json);
        }
    }

    private void sendError(HttpExchange exchange, int status, String errorCode, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("status", status);
        err.put("errorCode", errorCode);
        err.put("message", message);
        err.put("timestamp", Instant.now());
        sendJson(exchange, status, err);
    }

    private static void addCorsHeaders(Headers headers) {
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type, Authorization");
        headers.set("Access-Control-Expose-Headers", "Content-Disposition, X-Saved-File-Path");
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static long parseLongQuery(Map<String, String> query, String key, long fallback) {
        String val = query.get(key);
        if (val == null || val.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(val.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static Integer parseIntOrNull(String val) {
        if (val == null || val.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        return node.get(field).asText();
    }

    @Override
    public void close() {
        sseKeepalive.shutdownNow();
        sseBroadcaster.close();
        server.stop(0);
    }
}

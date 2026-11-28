package com.apexpulse.market;

import com.apexpulse.market.config.AppConfig;
import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.MutualFundDao;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.db.WatchlistDao;
import com.apexpulse.market.engine.ConcurrencyStressService;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TechnicalAnalysisService;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.io.CompanyNewsAndEventsService;
import com.apexpulse.market.io.GeminiAiService;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.io.MutualFundService;
import com.apexpulse.market.web.ApiServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Application entry point wiring AppConfig, HikariCP/JDBC persistence, file handling,
 * live NSE/BSE & AMFI Mutual Fund feeds, technical analysis, rate-limited Gemini AI,
 * scheduled DB backups, 3:15 PM IST MIS auto square-off, and HTTPS/REST/SSE server.
 */
public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Integer explicitPort = resolveExplicitPort(args);
        boolean openBrowser = hasFlag(args, "--open");
        Path projectRoot = Path.of("").toAbsolutePath().normalize();
        AppConfig config = AppConfig.load(projectRoot, explicitPort);
        com.apexpulse.market.security.PanProtector.initializePersistentKey(config.dataDir());

        MarketFileService fileService = new MarketFileService(config.dataDir());
        DatabaseManager db = new DatabaseManager(
                config.jdbcUrl(), config.dbUsername(), config.dbPassword(), config.dbMaxPoolSize());
        UserDao userDao = new UserDao(db);
        StockDao stockDao = new StockDao(db);
        PortfolioDao portfolioDao = new PortfolioDao(db);
        TransactionDao transactionDao = new TransactionDao(db);
        WatchlistDao watchlistDao = new WatchlistDao(db);
        MutualFundDao mutualFundDao = new MutualFundDao(db);

        MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService, true);
        MutualFundService mutualFundService = new MutualFundService(true);
        TradingService trading = new TradingService(
                db, userDao, portfolioDao, transactionDao, watchlistDao, mutualFundDao,
                market, fileService, mutualFundService);
        trading.setAdminInviteCode(config.adminInviteCode());
        ConcurrencyStressService stressService = new ConcurrencyStressService(trading, market);
        TechnicalAnalysisService technicals = new TechnicalAnalysisService();
        CompanyNewsAndEventsService newsService = new CompanyNewsAndEventsService();
        GeminiAiService geminiService = new GeminiAiService(projectRoot);
        geminiService.setRateLimitPerMinute(config.aiRateLimitPerMinute());

        ApiServer apiServer = bindServer(config, db, market, trading, stressService,
                fileService, technicals, newsService, geminiService, mutualFundService);

        ScheduledExecutorService maintenanceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "apex-maintenance-scheduler");
            t.setDaemon(true);
            return t;
        });

        // 1) Scheduled H2 ZIP database backups
        maintenanceScheduler.scheduleAtFixedRate(() -> {
            try {
                Path backup = db.triggerBackup(config.dataDir().resolve("backups"));
                if (backup != null) {
                    LOG.info("Scheduled DB backup written to {}", backup);
                }
            } catch (Exception ex) {
                LOG.warn("Scheduled backup skipped: {}", ex.getMessage());
            }
        }, config.backupIntervalMinutes(), config.backupIntervalMinutes(), TimeUnit.MINUTES);

        // 2) Exchange-calendar-aware scheduler: 9:15 AM AMO open pass, 3:15 PM MIS square-off, 3:31 PM DAY expiry, daily SIPs & Ex-Date corporate actions
        AtomicReference<LocalDate> lastSquareOffDay = new AtomicReference<>();
        AtomicReference<LocalDate> lastDayExpiryDay = new AtomicReference<>();
        AtomicReference<LocalDate> lastDailyMaintenanceDay = new AtomicReference<>();
        maintenanceScheduler.scheduleAtFixedRate(() -> {
            try {
                ZonedDateTime nowIst = ZonedDateTime.now(IST);
                LocalDate today = nowIst.toLocalDate();
                DayOfWeek dow = nowIst.getDayOfWeek();
                boolean weekday = dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY;
                boolean tradingDay = weekday && trading.getMarketConfigDao().getHolidayDescription(today) == null;

                if (!today.equals(lastDailyMaintenanceDay.get())) {
                    lastDailyMaintenanceDay.set(today);
                    var ranSips = trading.processDueSips();
                    if (!ranSips.isEmpty()) {
                        LOG.info("SIP Scheduler auto-executed {} due installment(s)", ranSips.size());
                    }
                    var appliedCorp = trading.processDueCorporateActions();
                    if (!appliedCorp.isEmpty()) {
                        LOG.info("Ex-Date Scheduler applied {} corporate action(s)", appliedCorp.size());
                    }
                }

                if (tradingDay && !nowIst.toLocalTime().isBefore(LocalTime.of(9, 15))
                        && nowIst.toLocalTime().isBefore(LocalTime.of(9, 20))) {
                    trading.processPendingLimitOrders();
                }

                if (tradingDay && !nowIst.toLocalTime().isBefore(LocalTime.of(15, 15))
                        && nowIst.toLocalTime().isBefore(LocalTime.of(15, 30))
                        && !today.equals(lastSquareOffDay.get())) {
                    lastSquareOffDay.set(today);
                    var closed = trading.squareOffOpenMisPositions();
                    if (!closed.isEmpty()) {
                        LOG.info("MIS 3:15 PM auto square-off closed {} open intraday position(s)", closed.size());
                    }
                }

                if (tradingDay && !nowIst.toLocalTime().isBefore(LocalTime.of(15, 31))
                        && !today.equals(lastDayExpiryDay.get())) {
                    lastDayExpiryDay.set(today);
                    var expired = trading.expireDayOrders();
                    if (!expired.isEmpty()) {
                        LOG.info("Close Scheduler expired {} pending DAY order(s)", expired.size());
                    }
                }
            } catch (Exception ex) {
                LOG.warn("Maintenance scheduler check failed: {}", ex.getMessage());
            }
        }, 15, 30, TimeUnit.SECONDS);

        CountDownLatch shutdownLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("[ApexGroww] Shutting down gracefully...");
            maintenanceScheduler.shutdownNow();
            apiServer.close();
            trading.close();
            mutualFundService.close();
            market.close();
            db.close();
            shutdownLatch.countDown();
        }, "apexpulse-shutdown"));

        market.start();
        apiServer.start();

        String scheme = (config.httpsEnabled() && !config.keystorePath().isBlank()) ? "https" : "http";
        String appUrl = scheme + "://localhost:" + apiServer.getPort();
        LOG.info("=================================================================");
        LOG.info("  ApexGroww - Real-World Stock, Mutual Fund & Demat Platform");
        LOG.info("  Web Terminal & API : {}", appUrl);
        LOG.info("  SSE Live Feed      : {}/api/stream", appUrl);
        LOG.info("  JDBC Database      : {}", config.jdbcUrl());
        LOG.info("  Auth Guard (JWT/Bearer) : {}", config.requireAuth());
        LOG.info("  Admin Invite Code  : {}", config.adminInviteCode());
        LOG.info("  Gemini AI Copilot  : {}", geminiService.isConfigured() ? "CONFIGURED (Educational Mode)" : "OFF");
        LOG.info("  Press Ctrl+C or close this window to stop the server.");
        LOG.info("=================================================================");

        if (openBrowser) {
            launchBrowserQuietly(appUrl);
        }

        shutdownLatch.await();
    }

    private static void launchBrowserQuietly(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean hasFlag(String[] args, String flag) {
        if (args == null) return false;
        for (String arg : args) {
            if (flag.equalsIgnoreCase(arg)) return true;
        }
        return false;
    }

    private static ApiServer bindServer(
            AppConfig config,
            DatabaseManager db,
            MarketSimulatorEngine market,
            TradingService trading,
            ConcurrencyStressService stressService,
            MarketFileService fileService,
            TechnicalAnalysisService technicals,
            CompanyNewsAndEventsService newsService,
            GeminiAiService geminiService,
            MutualFundService mutualFundService
    ) throws Exception {
        Integer explicitPort = config.serverPort();
        boolean auth = config.requireAuth();
        if (explicitPort != null) {
            return new ApiServer(explicitPort, db, market, trading, stressService,
                    fileService, technicals, newsService, geminiService, mutualFundService, auth, config);
        }
        for (int candidate = 8080; candidate <= 8099; candidate++) {
            try {
                return new ApiServer(candidate, db, market, trading, stressService,
                        fileService, technicals, newsService, geminiService, mutualFundService, auth, config);
            } catch (java.net.BindException inUse) {
                if (candidate == 8099) throw inUse;
            }
        }
        return new ApiServer(0, db, market, trading, stressService,
                fileService, technicals, newsService, geminiService, mutualFundService, auth, config);
    }

    private static Integer resolveExplicitPort(String[] args) {
        if (args != null) {
            for (String arg : args) {
                if (arg != null && !arg.startsWith("--")) {
                    try {
                        return Integer.parseInt(arg.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        String envPort = System.getenv("PORT");
        if (envPort != null && !envPort.isBlank()) {
            try {
                return Integer.parseInt(envPort.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }
}

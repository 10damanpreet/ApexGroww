package com.apexpulse.market.engine;

import com.apexpulse.market.db.CorporateActionDao;
import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.ExternalAndGoalDao;
import com.apexpulse.market.db.MarketConfigDao;
import com.apexpulse.market.db.MutualFundDao;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.PriceAlertDao;
import com.apexpulse.market.db.TaxLotDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.db.WatchlistDao;
import com.apexpulse.market.exception.DuplicateUserException;
import com.apexpulse.market.exception.InsufficientFundsException;
import com.apexpulse.market.exception.InsufficientSharesException;
import com.apexpulse.market.exception.InvalidOrderException;
import com.apexpulse.market.exception.MarketClosedException;
import com.apexpulse.market.exception.MarketException;
import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.exception.StockNotFoundException;
import com.apexpulse.market.exception.UserNotFoundException;
import com.apexpulse.market.io.AlertNotifier;
import com.apexpulse.market.io.EmailAndPushAlertNotifier;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.io.MutualFundService;
import com.apexpulse.market.model.AlertNotification;
import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.CorporateAction;
import com.apexpulse.market.model.ExternalHolding;
import com.apexpulse.market.model.FinancialGoal;
import com.apexpulse.market.model.MarketIndexQuote;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.MutualFundHolding;
import com.apexpulse.market.model.MutualFundInfo;
import com.apexpulse.market.model.NseHoliday;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.OrderValidity;
import com.apexpulse.market.model.PortfolioHistoryPoint;
import com.apexpulse.market.model.PortfolioPosition;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.PriceAlert;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.ProductType;
import com.apexpulse.market.model.SipPlan;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.TaxLot;
import com.apexpulse.market.model.TaxPnlReport;
import com.apexpulse.market.model.TradeRequest;
import com.apexpulse.market.model.TransactionRecord;
import com.apexpulse.market.model.UserAccount;
import com.apexpulse.market.model.WatchlistRecord;
import com.apexpulse.market.security.MockSmsOtpProvider;
import com.apexpulse.market.security.OtpProvider;
import com.apexpulse.market.security.PanProtector;
import com.apexpulse.market.security.PasswordHasher;
import com.apexpulse.market.security.SecurityAuditDao;
import com.apexpulse.market.security.SessionManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Thread-safe trading and portfolio management service.
 * Enforces deterministic lock ordering (userLock -> stockLock), synchronized account
 * balance updates, and atomic JDBC transactions to prevent race conditions.
 */
public class TradingService implements AutoCloseable {
    public interface TradeListener {
        void onTradeEvent(TransactionRecord record);
    }

    public record AuthSession(UserAccount.UserAccountSnapshot user, String token) {
    }

    private final DatabaseManager db;
    private final UserDao userDao;
    private final PortfolioDao portfolioDao;
    private final TransactionDao transactionDao;
    private final WatchlistDao watchlistDao;
    private final MutualFundDao mutualFundDao;
    private final TaxLotDao taxLotDao;
    private final CorporateActionDao corporateActionDao;
    private final PriceAlertDao priceAlertDao;
    private final ExternalAndGoalDao externalGoalDao;
    private final MarketConfigDao marketConfigDao;
    private final AlertNotifier alertNotifier;
    private final SecurityAuditDao auditDao;
    private final SessionManager sessionManager;
    private final OtpProvider otpProvider;
    private final ChargesCalculator chargesCalculator;
    private final TaxPnlService taxPnlService;
    private final MarketSimulatorEngine market;
    private final MarketFileService fileService;
    private final MutualFundService mutualFundService;
    private volatile String adminInviteCode = "ADM-TEST-99";

    private final ConcurrentHashMap<Long, UserAccount> accountCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ReentrantLock> userLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ReentrantLock> stockLocks = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<TradeListener> tradeListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<PriceAlert>> alertListeners = new CopyOnWriteArrayList<>();

    private final ExecutorService limitOrderWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "limit-order-matcher");
        t.setDaemon(true);
        return t;
    });

    public TradingService(
            DatabaseManager db,
            UserDao userDao,
            PortfolioDao portfolioDao,
            TransactionDao transactionDao,
            MarketSimulatorEngine market,
            MarketFileService fileService
    ) throws MarketException {
        this(db, userDao, portfolioDao, transactionDao, new WatchlistDao(db), new MutualFundDao(db),
                market, fileService, new MutualFundService(false));
    }

    public TradingService(
            DatabaseManager db,
            UserDao userDao,
            PortfolioDao portfolioDao,
            TransactionDao transactionDao,
            WatchlistDao watchlistDao,
            MutualFundDao mutualFundDao,
            MarketSimulatorEngine market,
            MarketFileService fileService,
            MutualFundService mutualFundService
    ) throws MarketException {
        this(db, userDao, portfolioDao, transactionDao, watchlistDao, mutualFundDao,
                new TaxLotDao(db), new CorporateActionDao(db), new PriceAlertDao(db),
                new ExternalAndGoalDao(db), new SecurityAuditDao(db), new SessionManager(db),
                new MockSmsOtpProvider(), new IndianEquityChargesCalculator(), new TaxPnlService(),
                market, fileService, mutualFundService);
    }

    public TradingService(
            DatabaseManager db,
            UserDao userDao,
            PortfolioDao portfolioDao,
            TransactionDao transactionDao,
            WatchlistDao watchlistDao,
            MutualFundDao mutualFundDao,
            TaxLotDao taxLotDao,
            CorporateActionDao corporateActionDao,
            PriceAlertDao priceAlertDao,
            ExternalAndGoalDao externalGoalDao,
            SecurityAuditDao auditDao,
            SessionManager sessionManager,
            OtpProvider otpProvider,
            ChargesCalculator chargesCalculator,
            TaxPnlService taxPnlService,
            MarketSimulatorEngine market,
            MarketFileService fileService,
            MutualFundService mutualFundService
    ) throws MarketException {
        this.db = db;
        this.userDao = userDao;
        this.portfolioDao = portfolioDao;
        this.transactionDao = transactionDao;
        this.watchlistDao = watchlistDao;
        this.mutualFundDao = mutualFundDao;
        this.taxLotDao = taxLotDao;
        this.corporateActionDao = corporateActionDao;
        this.priceAlertDao = priceAlertDao;
        this.externalGoalDao = externalGoalDao;
        this.marketConfigDao = new MarketConfigDao(db);
        this.alertNotifier = new EmailAndPushAlertNotifier(db);
        this.auditDao = auditDao;
        this.sessionManager = sessionManager;
        this.otpProvider = otpProvider;
        this.chargesCalculator = chargesCalculator;
        this.taxPnlService = taxPnlService;
        this.market = market;
        this.fileService = fileService;
        this.mutualFundService = mutualFundService;

        this.market.setMarketConfigDao(this.marketConfigDao);
        this.corporateActionDao.seedDefaultActionsIfEmpty();
        bootstrapDefaultAccounts();
        this.market.setLimitMatcherCallback(this::scheduleLimitOrderCheck);
        this.market.setAlertCheckCallback(this::evaluatePriceAlerts);
    }

    public void setAdminInviteCode(String adminInviteCode) {
        if (adminInviteCode != null && !adminInviteCode.isBlank()) {
            this.adminInviteCode = adminInviteCode.trim();
        }
    }

    public MarketConfigDao getMarketConfigDao() {
        return marketConfigDao;
    }

    public AlertNotifier getAlertNotifier() {
        return alertNotifier;
    }

    private void bootstrapDefaultAccounts() throws MarketException {
        List<UserAccount> existing = userDao.findAll();
        for (UserAccount acc : existing) {
            accountCache.put(acc.getId(), acc);
        }
    }

    public void addTradeListener(TradeListener listener) {
        tradeListeners.addIfAbsent(listener);
    }

    public void removeTradeListener(TradeListener listener) {
        tradeListeners.remove(listener);
    }

    private ReentrantLock lockForUser(long userId) {
        return userLocks.computeIfAbsent(userId, id -> new ReentrantLock(true));
    }

    private ReentrantLock lockForStock(String symbol) {
        return stockLocks.computeIfAbsent(symbol, s -> new ReentrantLock(true));
    }

    public List<UserAccount.UserAccountSnapshot> listUsers() throws PersistenceException {
        List<UserAccount> users = userDao.findAll();
        for (UserAccount u : users) {
            accountCache.putIfAbsent(u.getId(), u);
        }
        return users.stream().map(UserAccount::snapshot).toList();
    }

    public UserAccount getOrLoadUser(long userId) throws PersistenceException, UserNotFoundException {
        UserAccount cached = accountCache.get(userId);
        if (cached != null) {
            return cached;
        }
        UserAccount loaded = userDao.getById(userId);
        accountCache.put(userId, loaded);
        return loaded;
    }

    public SessionManager getSessionManager() {
        return sessionManager;
    }

    public OtpProvider getOtpProvider() {
        return otpProvider;
    }

    public void addAlertListener(Consumer<PriceAlert> listener) {
        alertListeners.addIfAbsent(listener);
    }

    public OtpProvider.OtpIssueResult requestOtp(String targetPhone, String purpose) throws InvalidOrderException {
        String cleanPhone = targetPhone == null ? "" : targetPhone.trim();
        if (!cleanPhone.matches("[6-9][0-9]{9}") && !cleanPhone.contains("@")) {
            throw new InvalidOrderException("Valid 10-digit Indian mobile number or email is required for OTP");
        }
        return otpProvider.issueOtp(cleanPhone, purpose);
    }

    public OtpProvider.OtpIssueResult requestOtpForUser(long userId, String purpose)
            throws PersistenceException, UserNotFoundException {
        UserAccount user = getOrLoadUser(userId);
        String phone = user.getPhone();
        String target = (phone != null && phone.matches("[6-9][0-9]{9}"))
                ? phone
                : (user.getEmail() != null && !user.getEmail().isBlank() ? user.getEmail() : "9876543210");
        return otpProvider.issueOtp(target, purpose);
    }

    public OtpProvider.OtpIssueResult requestOtpForUsername(String username, String purpose)
            throws MarketException {
        if (username == null || username.isBlank()) {
            throw new InvalidOrderException("Username is required for password reset");
        }
        UserAccount user = userDao.findByUsername(username.trim())
                .orElseThrow(() -> new UserNotFoundException(-1L));
        String target = (user.getPhone() != null && user.getPhone().matches("[6-9][0-9]{9}"))
                ? user.getPhone()
                : (user.getEmail() != null && !user.getEmail().isBlank() ? user.getEmail() : "9876543210");
        auditDao.log(user.getId(), "FORGOT_PASSWORD_OTP", "Requested recovery OTP");
        return otpProvider.issueOtp(target, purpose != null ? purpose : "FORGOT_PASSWORD");
    }

    public UserAccount.UserAccountSnapshot createUser(String username, String displayName, BigDecimal initialCash)
            throws InvalidOrderException, PersistenceException, DuplicateUserException {
        return createUser(username, displayName, "", "", "", "Apex@2026", true, initialCash);
    }

    public AuthSession createUserWithOtp(
            String username,
            String displayName,
            String panNumber,
            String phone,
            String password,
            BigDecimal initialCash,
            String otpChallengeId,
            String otpCode
    ) throws MarketException {
        return createUserWithOptions(username, displayName, panNumber, phone, "", password, true,
                initialCash, otpChallengeId, otpCode);
    }

    public AuthSession createUserWithOptions(
            String username,
            String displayName,
            String panNumber,
            String phone,
            String email,
            String password,
            boolean consentGiven,
            BigDecimal initialCash,
            String otpChallengeId,
            String otpCode
    ) throws MarketException {
        if (otpChallengeId != null && !otpChallengeId.isBlank()) {
            boolean ok = otpProvider.verifyOtp(otpChallengeId, otpCode, "REGISTER");
            if (!ok) {
                throw new InvalidOrderException("Invalid or expired mobile verification OTP");
            }
        }
        UserAccount.UserAccountSnapshot created = createUser(
                username, displayName, panNumber, phone, email, password, consentGiven, initialCash);
        String token = sessionManager.createSession(created.id());
        return new AuthSession(created, token);
    }

    public UserAccount.UserAccountSnapshot createUser(
            String username,
            String displayName,
            String panNumber,
            String phone,
            String password,
            BigDecimal initialCash
    ) throws InvalidOrderException, PersistenceException, DuplicateUserException {
        return createUser(username, displayName, panNumber, phone, "", password, true, initialCash);
    }

    public UserAccount.UserAccountSnapshot createUser(
            String username,
            String displayName,
            String panNumber,
            String phone,
            String email,
            String password,
            boolean consentGiven,
            BigDecimal initialCash
    ) throws InvalidOrderException, PersistenceException, DuplicateUserException {
        if (username == null || username.isBlank() || !username.trim().matches("[A-Za-z0-9_.-]{3,32}")) {
            throw new InvalidOrderException("Username must be 3-32 characters (letters, digits, _, ., -)");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new InvalidOrderException("Full name is required to open an account");
        }
        if (!consentGiven) {
            throw new InvalidOrderException("Data privacy consent (DPDP Act) must be accepted before signup");
        }
        String cleanPan = panNumber == null ? "" : panNumber.trim().toUpperCase();
        if (!cleanPan.isBlank() && !cleanPan.matches("[A-Z]{5}[0-9]{4}[A-Z]")) {
            throw new InvalidOrderException("Provided PAN must match 10-character format (e.g. ABCDE1234F)");
        }
        String cleanPhone = phone == null ? "" : phone.trim();
        if (!cleanPhone.isBlank() && !cleanPhone.matches("[6-9][0-9]{9}")) {
            throw new InvalidOrderException("Provided mobile number must be 10 Indian digits");
        }
        String cleanEmail = email == null ? "" : email.trim();
        String cleanPass = password == null ? "" : password.trim();
        if (!PasswordHasher.isStrongPassword(cleanPass, username)) {
            throw new InvalidOrderException("Password must be at least 8 characters with letters & digits and must not be a common or username-matching password");
        }
        BigDecimal cash = initialCash != null ? initialCash.setScale(2, RoundingMode.HALF_UP) : new BigDecimal("100000.00");
        if (cash.compareTo(BigDecimal.ZERO) <= 0 || cash.compareTo(new BigDecimal("100000000.00")) > 0) {
            throw new InvalidOrderException("Initial wallet deposit must be between INR 1 and INR 10,00,00,000");
        }

        String dematId = generateDematBoId();
        String passHash = PasswordHasher.hashPassword(cleanPass);
        UserAccount created = userDao.create(username, displayName, cleanPan, cleanPhone, cleanEmail,
                dematId, passHash, "USER", false, true, cash);
        accountCache.put(created.getId(), created);
        watchlistDao.createWatchlist(created.getId(), "My Watchlist");
        auditDao.log(created.getId(), "ACCOUNT_CREATED",
                "Opened Demat " + dematId + (cleanPan.isBlank() ? " (DPDP No-PAN mode)" : " PAN=" + PanProtector.maskPan(cleanPan)));
        return created.snapshot();
    }

    public UserAccount.UserAccountSnapshot loginUser(String username, String password) throws MarketException {
        return loginUserWithSession(username, password).user();
    }

    public AuthSession loginUserWithSession(String username, String password) throws MarketException {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new InvalidOrderException("Username and password are required");
        }
        UserDao.AuthRecord auth = userDao.findAuthRecordByUsername(username.trim())
                .orElseThrow(() -> new MarketException("INVALID_CREDENTIALS", 401, "Invalid username or password"));

        UserAccount user = auth.account();
        if (auth.lockedUntil() != null && Instant.now().isBefore(auth.lockedUntil())) {
            auditDao.log(user.getId(), "LOGIN_LOCKED", "Blocked attempt during 5-minute security lockout");
            throw new MarketException("ACCOUNT_LOCKED", 423,
                    "Account temporarily locked after repeated failed login attempts. Try again later.");
        }

        if (!PasswordHasher.verify(password.trim(), auth.passwordHash())) {
            int nextFails = auth.failedAttempts() + 1;
            Instant lockUntil = nextFails >= 5 ? Instant.now().plusSeconds(300) : null;
            userDao.updateLoginSecurityState(user.getId(), nextFails, lockUntil, null);
            auditDao.log(user.getId(), "LOGIN_FAILED", "Failed credential check #" + nextFails);
            throw new MarketException("INVALID_CREDENTIALS", 401,
                    nextFails >= 5
                            ? "Account locked for 5 minutes after 5 failed password attempts."
                            : "Invalid username or password (" + (5 - nextFails) + " attempts remaining)");
        }

        String upgradedHash = PasswordHasher.needsRehash(auth.passwordHash())
                ? PasswordHasher.hashPassword(password.trim())
                : null;
        if (auth.failedAttempts() > 0 || auth.lockedUntil() != null || upgradedHash != null) {
            userDao.updateLoginSecurityState(user.getId(), 0, null, upgradedHash);
        }
        String token = sessionManager.createSession(user.getId());
        accountCache.put(user.getId(), user);
        auditDao.log(user.getId(), "LOGIN_SUCCESS",
                "Authenticated via OWASP PBKDF2-SHA256" + (user.isMustChangePassword() ? " (Password Reset Required)" : ""));
        return new AuthSession(user.snapshot(), token);
    }

    public void logoutSession(String rawBearerToken) {
        sessionManager.revokeSession(rawBearerToken);
    }

    public AuthSession changePassword(long userId, String currentPassword, String newPassword) throws MarketException {
        if (currentPassword == null || currentPassword.isBlank() || newPassword == null || newPassword.isBlank()) {
            throw new InvalidOrderException("Current and new password are required");
        }
        UserDao.AuthRecord auth = userDao.findAuthRecordById(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));
        if (!PasswordHasher.verify(currentPassword.trim(), auth.passwordHash())) {
            throw new MarketException("INVALID_CREDENTIALS", 401, "Current password is incorrect");
        }
        if (currentPassword.trim().equals(newPassword.trim())) {
            throw new InvalidOrderException("New password must differ from current password");
        }
        if (!PasswordHasher.isStrongPassword(newPassword, auth.account().getUsername())) {
            throw new InvalidOrderException("New password must be 8+ characters with letters & digits and not common/matching username");
        }
        String nextHash = PasswordHasher.hashPassword(newPassword.trim());
        userDao.updatePasswordAndResetFlag(userId, nextHash, false);
        sessionManager.revokeAllForUser(userId);
        String freshToken = sessionManager.createSession(userId);
        UserAccount refreshed = userDao.getById(userId);
        accountCache.put(userId, refreshed);
        auditDao.log(userId, "PASSWORD_CHANGED", "Updated PBKDF2 password & rotated all active sessions");
        return new AuthSession(refreshed.snapshot(), freshToken);
    }

    public UserAccount.UserAccountSnapshot forgotPasswordWithOtp(
            String username, String otpChallengeId, String otpCode, String newPassword) throws MarketException {
        if (username == null || username.isBlank()) {
            throw new InvalidOrderException("Username is required");
        }
        UserDao.AuthRecord auth = userDao.findAuthRecordByUsername(username.trim())
                .orElseThrow(() -> new UserNotFoundException(-1L));
        if (otpChallengeId == null || otpChallengeId.isBlank()
                || !otpProvider.verifyOtp(otpChallengeId, otpCode, "FORGOT_PASSWORD")) {
            throw new InvalidOrderException("Invalid or expired password reset OTP");
        }
        if (!PasswordHasher.isStrongPassword(newPassword, auth.account().getUsername())) {
            throw new InvalidOrderException("New password must be 8+ characters with letters & digits and not a common password");
        }
        userDao.updatePasswordAndResetFlag(auth.account().getId(), PasswordHasher.hashPassword(newPassword.trim()), false);
        sessionManager.revokeAllForUser(auth.account().getId());
        UserAccount updated = userDao.getById(auth.account().getId());
        accountCache.put(updated.getId(), updated);
        auditDao.log(updated.getId(), "PASSWORD_RESET_OTP", "Password recovered via OTP & sessions revoked");
        return updated.snapshot();
    }

    public int logoutAllDevices(long userId) throws MarketException {
        getOrLoadUser(userId);
        int count = sessionManager.revokeAllForUser(userId);
        auditDao.log(userId, "LOGOUT_ALL_DEVICES", "Revoked " + count + " active Bearer session(s)");
        return count;
    }

    public Map<String, Object> exportUserPersonalData(long userId) throws MarketException {
        PortfolioSummary portfolio = getPortfolioSummary(userId);
        List<TransactionRecord> txs = transactionDao.findAllByUserChronological(userId);
        List<MutualFundHolding> mfs = getMutualFundHoldings(userId);
        List<PriceAlert> alerts = getPriceAlerts(userId);
        List<ExternalHolding> external = getExternalHoldings(userId);
        List<FinancialGoal> goals = getFinancialGoals(userId);
        List<SecurityAuditDao.SecurityAuditEntry> audits = auditDao.findByUser(userId, 200);
        String decryptedPan = userDao.readDecryptedPanForExport(userId);

        Map<String, Object> bundle = new java.util.LinkedHashMap<>();
        bundle.put("exportedAt", Instant.now().toString());
        bundle.put("dpdpComplianceNotice", "Personal Demat data export generated under DPDP Act right to access.");
        bundle.put("profile", portfolio.user());
        bundle.put("decryptedPan", decryptedPan);
        bundle.put("walletSummary", Map.of(
                "cashBalance", portfolio.cashBalance(),
                "reservedCash", portfolio.reservedCash(),
                "availableCashBalance", portfolio.availableCashBalance(),
                "investedValue", portfolio.investedValue(),
                "totalEquity", portfolio.totalEquity()
        ));
        bundle.put("equityHoldings", portfolio.positions());
        bundle.put("tradeTransactions", txs);
        bundle.put("mutualFundHoldings", mfs);
        bundle.put("externalHoldings", external);
        bundle.put("priceAlerts", alerts);
        bundle.put("financialGoals", goals);
        bundle.put("securityAuditLog", audits);
        auditDao.log(userId, "DPDP_DATA_EXPORTED", "Investor exported complete personal data bundle");
        return bundle;
    }

    public void deleteUserAccount(long userId, String password) throws MarketException {
        if (password == null || password.isBlank()) {
            throw new InvalidOrderException("Password confirmation is required to permanently delete account");
        }
        UserDao.AuthRecord auth = userDao.findAuthRecordById(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));
        if (!PasswordHasher.verify(password.trim(), auth.passwordHash())) {
            throw new MarketException("INVALID_CREDENTIALS", 401, "Incorrect password confirmation");
        }
        sessionManager.revokeAllForUser(userId);
        userDao.deleteUser(userId);
        accountCache.remove(userId);
        userLocks.remove(userId);
    }

    private static String generateDematBoId() {
        long suffix = 10_000_000L + java.util.concurrent.ThreadLocalRandom.current().nextLong(90_000_000L);
        return "12081600" + suffix;
    }

    public UserAccount.UserAccountSnapshot depositCash(long userId, BigDecimal amount) throws MarketException {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("Deposit amount must be positive");
        }
        BigDecimal scaled = amount.setScale(2, RoundingMode.HALF_UP);
        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount account = getOrLoadUser(userId);
            BigDecimal updatedBalance = db.inTransaction(conn -> {
                UserAccount dbUser = userDao.findById(conn, userId)
                        .orElseThrow(() -> new UserNotFoundException(userId));
                BigDecimal next = dbUser.getCashBalance().add(scaled).setScale(2, RoundingMode.HALF_UP);
                userDao.updateCashBalance(conn, userId, next);
                return next;
            });
            account.setCashBalance(updatedBalance);
            auditDao.log(userId, "CASH_DEPOSIT", "Added INR " + scaled.toPlainString());
            return account.snapshot();
        } finally {
            uLock.unlock();
        }
    }

    public UserAccount.UserAccountSnapshot withdrawCash(
            long userId, BigDecimal amount, String otpChallengeId, String otpCode) throws MarketException {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("Withdrawal amount must be positive");
        }
        if (otpChallengeId == null || otpChallengeId.isBlank()
                || !otpProvider.verifyOtp(otpChallengeId, otpCode, "WITHDRAW")) {
            throw new InvalidOrderException("Valid 6-digit OTP verification is required for wallet withdrawals");
        }
        BigDecimal scaled = amount.setScale(2, RoundingMode.HALF_UP);
        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount account = getOrLoadUser(userId);
            BigDecimal updatedBalance = db.inTransaction(conn -> {
                UserAccount dbUser = userDao.findById(conn, userId)
                        .orElseThrow(() -> new UserNotFoundException(userId));
                BigDecimal available = dbUser.getAvailableCash();
                if (available.compareTo(scaled) < 0) {
                    throw new InsufficientFundsException(scaled, available);
                }
                BigDecimal next = dbUser.getCashBalance().subtract(scaled).setScale(2, RoundingMode.HALF_UP);
                userDao.updateCashBalance(conn, userId, next);
                return next;
            });
            account.setCashBalance(updatedBalance);
            auditDao.log(userId, "CASH_WITHDRAWAL", "Withdrew INR " + scaled.toPlainString() + " via 2FA OTP");
            return account.snapshot();
        } finally {
            uLock.unlock();
        }
    }

    public ChargesBreakdown previewCharges(
            OrderSide side, ProductType product, String symbol, BigDecimal optionalPrice, int quantity)
            throws StockNotFoundException, InvalidOrderException {
        if (quantity <= 0) {
            throw new InvalidOrderException("Quantity must be positive");
        }
        Stock stock = market.getStock(symbol);
        OrderSide effSide = side != null ? side : OrderSide.BUY;
        BigDecimal fillRef = effSide == OrderSide.BUY ? stock.getCurrentAsk() : stock.getCurrentBid();
        BigDecimal price = (optionalPrice != null && optionalPrice.compareTo(BigDecimal.ZERO) > 0)
                ? optionalPrice : fillRef;
        MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
        return chargesCalculator.calculate(
                effSide,
                product != null ? product : ProductType.CNC,
                stock.getExchange(),
                price,
                quantity,
                rules
        );
    }

    public TransactionRecord submitOrder(TradeRequest request) throws MarketException {
        return submitOrder(request, true);
    }

    public TransactionRecord submitOrder(TradeRequest request, boolean requireMarketOpen) throws MarketException {
        validateBasicRequest(request);
        if (requireMarketOpen && !market.isRunning()) {
            throw new MarketClosedException("Market simulator is currently paused. Resume the market feed to trade.");
        }
        if (requireMarketOpen
                && request.orderType() == OrderType.MARKET
                && !market.getExchangeSessionStatus().exchangeOpen()) {
            throw new MarketClosedException(
                    market.getExchangeSessionStatus().detailMessage()
                            + ". Select Advance (AMO) to book for next open, or switch to Simulated mode."
            );
        }

        String symbol = Stock.normalizeSymbol(request.symbol());
        Stock stock = market.getStock(symbol);
        validatePriceBands(request, stock);
        ReentrantLock uLock = lockForUser(request.userId());
        ReentrantLock sLock = lockForStock(symbol);

        // Strict canonical lock order: always acquire userLock before stockLock (deadlock-free).
        uLock.lock();
        try {
            sLock.lock();
            try {
                UserAccount cachedAccount = getOrLoadUser(request.userId());
                if (request.orderType() == OrderType.LIMIT
                        || request.orderType() == OrderType.STOP_LOSS
                        || request.orderType() == OrderType.AMO) {
                    return handlePendingOrTriggerSubmission(request, cachedAccount, stock);
                }
                return executeMarketOrderLocked(request, cachedAccount, stock, requireMarketOpen);
            } finally {
                sLock.unlock();
            }
        } finally {
            uLock.unlock();
        }
    }

    private static void validateBasicRequest(TradeRequest req) throws InvalidOrderException {
        if (req == null) {
            throw new InvalidOrderException("Trade request payload is missing");
        }
        if (req.userId() <= 0) {
            throw new InvalidOrderException("Valid trader userId is required");
        }
        if (req.symbol() == null || req.symbol().isBlank()) {
            throw new InvalidOrderException("Stock symbol is required");
        }
        if (req.symbol().trim().startsWith("^")) {
            throw new InvalidOrderException("Market indices cannot be bought directly. Invest via Nifty/Sensex Index Mutual Funds.");
        }
        if (req.side() == null) {
            throw new InvalidOrderException("Order side (BUY/SELL) is required");
        }
        if (req.orderType() == null) {
            throw new InvalidOrderException("Order type (MARKET/LIMIT/STOP_LOSS/AMO) is required");
        }
        if (req.quantity() <= 0 || req.quantity() > 1_000_000) {
            throw new InvalidOrderException("Order quantity must be between 1 and 1,000,000 shares");
        }
        if (req.orderType() == OrderType.LIMIT || req.orderType() == OrderType.STOP_LOSS) {
            if (req.limitPrice() == null || req.limitPrice().compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidOrderException(req.orderType() + " orders require a positive target/trigger price");
            }
        }
        if (req.orderType() == OrderType.AMO && req.limitPrice() != null
                && req.limitPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("AMO limit price must be positive when specified");
        }
    }

    private void validatePriceBands(TradeRequest req, Stock stock) throws InvalidOrderException {
        if (req.limitPrice() == null) {
            return;
        }
        MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
        BigDecimal tick = rules.tickSize() != null && rules.tickSize().compareTo(BigDecimal.ZERO) > 0
                ? rules.tickSize() : new BigDecimal("0.05");
        BigDecimal circuitPct = rules.circuitLimitPct() != null && rules.circuitLimitPct().compareTo(BigDecimal.ZERO) > 0
                ? rules.circuitLimitPct() : new BigDecimal("0.20");
        BigDecimal scaled = req.limitPrice().setScale(2, RoundingMode.HALF_UP);
        if (scaled.remainder(tick).compareTo(BigDecimal.ZERO) != 0) {
            throw new InvalidOrderException("Order price INR " + scaled.toPlainString()
                    + " must be a valid INR " + tick.toPlainString() + " NSE/BSE tick size increment");
        }
        BigDecimal prevClose = stock.getPreviousClose();
        if ((req.orderType() == OrderType.LIMIT || req.orderType() == OrderType.STOP_LOSS)
                && prevClose.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal lower = prevClose.multiply(BigDecimal.ONE.subtract(circuitPct)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal upper = prevClose.multiply(BigDecimal.ONE.add(circuitPct)).setScale(2, RoundingMode.HALF_UP);
            if (scaled.compareTo(lower) < 0 || scaled.compareTo(upper) > 0) {
                throw new InvalidOrderException("Limit price INR " + scaled.toPlainString()
                        + " breaches +/-" + circuitPct.multiply(BigDecimal.valueOf(100)).intValue()
                        + "% daily circuit limit (INR " + lower + " - INR " + upper + ")");
            }
        }
    }

    private TransactionRecord handlePendingOrTriggerSubmission(TradeRequest req, UserAccount cachedAccount, Stock stock)
            throws MarketException {
        BigDecimal targetPrice = req.limitPrice() != null
                ? req.limitPrice().setScale(2, RoundingMode.HALF_UP)
                : null;
        BigDecimal fillQuote = req.side() == OrderSide.BUY ? stock.getCurrentAsk() : stock.getCurrentBid();
        boolean exchangeOpen = market.getExchangeSessionStatus().exchangeOpen();

        boolean immediatelyExecutable = exchangeOpen && req.orderType() != OrderType.AMO
                && targetPrice != null
                && isTriggered(req.orderType(), req.side(), targetPrice, stock.getCurrentPrice(), false);

        if (immediatelyExecutable) {
            return executeMarketOrderLocked(
                    new TradeRequest(req.userId(), stock.getSymbol(), req.side(), req.orderType(), req.quantity(),
                            targetPrice, req.effectiveProduct(), req.effectiveValidity()),
                    cachedAccount,
                    stock,
                    true
            );
        }

        // Reserve cash (BUY) or shares (SELL) atomically so resting orders cannot overcommit the same balance/inventory
        BigDecimal reservePrice = targetPrice != null ? targetPrice : fillQuote;
        ProductType prod = req.effectiveProduct();
        OrderValidity validity = req.effectiveValidity();
        MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
        BigDecimal reserveAmt = req.side() == OrderSide.BUY
                ? chargesCalculator.calculate(OrderSide.BUY, prod, stock.getExchange(), reservePrice, req.quantity(), rules).netAmount()
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        String threadName = Thread.currentThread().getName();
        String note = switch (req.orderType()) {
            case AMO -> targetPrice != null
                    ? String.format("Advance AMO %s Limit @ INR %s (%s)", req.side(), targetPrice.toPlainString(), prod)
                    : String.format("Advance AMO %s at next Market Open (%s)", req.side(), prod);
            case STOP_LOSS -> String.format("GTT / Stop-Loss %s trigger @ INR %s (%s/%s)",
                    req.side(), targetPrice.toPlainString(), prod, validity);
            default -> String.format("Resting %s LIMIT @ INR %s (%s/%s)",
                    req.side(), targetPrice.toPlainString(), prod, validity);
        };

        TransactionRecord pending = db.inTransaction(conn -> {
            if (req.side() == OrderSide.BUY) {
                UserAccount dbUser = userDao.findById(conn, req.userId())
                        .orElseThrow(() -> new UserNotFoundException(req.userId()));
                BigDecimal avail = dbUser.getAvailableCash();
                if (avail.compareTo(reserveAmt) < 0) {
                    throw new InsufficientFundsException(reserveAmt, avail);
                }
                BigDecimal nextRes = dbUser.getReservedCash().add(reserveAmt).setScale(2, RoundingMode.HALF_UP);
                userDao.updateReservedCash(conn, req.userId(), nextRes);
                cachedAccount.setReservedCash(nextRes);
            } else {
                Optional<PortfolioDao.HoldingRow> holdingOpt = portfolioDao.findHolding(conn, req.userId(), stock.getSymbol());
                int availShares = holdingOpt.map(PortfolioDao.HoldingRow::availableQuantity).orElse(0);
                if (availShares < req.quantity()) {
                    throw new InsufficientSharesException(stock.getSymbol(), req.quantity(), availShares);
                }
                PortfolioDao.HoldingRow holding = holdingOpt.get();
                portfolioDao.updateReservedQuantity(conn, req.userId(), stock.getSymbol(),
                        holding.reservedQuantity() + req.quantity());
            }

            return transactionDao.insert(conn, new TransactionRecord(
                    0L,
                    req.userId(),
                    cachedAccount.getUsername(),
                    stock.getSymbol(),
                    req.side(),
                    req.orderType(),
                    prod,
                    validity,
                    req.quantity(),
                    targetPrice,
                    null,
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    ChargesBreakdown.zero(BigDecimal.ZERO),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    reserveAmt,
                    OrderStatus.PENDING,
                    threadName,
                    note,
                    Instant.now()
            ));
        });

        fileService.appendTradeAuditLog(pending);
        auditDao.log(req.userId(), "ORDER_PLACED", note + " qty=" + req.quantity());
        notifyTradeListeners(pending);
        return pending;
    }

    private static boolean isTriggered(
            OrderType type, OrderSide side, BigDecimal limitOrTrigger, BigDecimal currentPrice, boolean allowAmo) {
        if (type == OrderType.AMO) {
            if (!allowAmo) {
                return false;
            }
            if (limitOrTrigger == null) {
                return true;
            }
            return (side == OrderSide.BUY && currentPrice.compareTo(limitOrTrigger) <= 0)
                    || (side == OrderSide.SELL && currentPrice.compareTo(limitOrTrigger) >= 0);
        }
        if (limitOrTrigger == null) {
            return false;
        }
        if (type == OrderType.STOP_LOSS) {
            return (side == OrderSide.BUY && currentPrice.compareTo(limitOrTrigger) >= 0)
                    || (side == OrderSide.SELL && currentPrice.compareTo(limitOrTrigger) <= 0);
        }
        return (side == OrderSide.BUY && currentPrice.compareTo(limitOrTrigger) <= 0)
                || (side == OrderSide.SELL && currentPrice.compareTo(limitOrTrigger) >= 0);
    }

    private TransactionRecord executeMarketOrderLocked(
            TradeRequest req, UserAccount cachedAccount, Stock stock, boolean logSecurityAudit)
            throws MarketException {
        BigDecimal rawQuote = req.side() == OrderSide.BUY ? stock.getCurrentAsk() : stock.getCurrentBid();
        final BigDecimal execPrice = (req.orderType() == OrderType.LIMIT && req.limitPrice() != null)
                ? (req.side() == OrderSide.BUY
                        ? rawQuote.min(req.limitPrice().setScale(2, RoundingMode.HALF_UP))
                        : rawQuote.max(req.limitPrice().setScale(2, RoundingMode.HALF_UP)))
                : rawQuote;
        ProductType prod = req.effectiveProduct();
        OrderValidity validity = req.effectiveValidity();
        MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
        ChargesBreakdown charges = chargesCalculator.calculate(
                req.side(), prod, stock.getExchange(), execPrice, req.quantity(), rules);
        BigDecimal totalAmount = charges.grossAmount();
        String threadName = Thread.currentThread().getName();
        Instant now = Instant.now();

        try {
            TradeOutcome outcome = db.inTransaction(conn -> applyTradeInDatabase(
                    conn, req, cachedAccount.getUsername(), stock.getSymbol(),
                    prod, validity, execPrice, charges, threadName, now
            ));
            cachedAccount.setCashBalance(outcome.updatedCashBalance());
            stock.recordTradedVolume(req.quantity());
            fileService.appendTradeAuditLog(outcome.record());
            if (logSecurityAudit) {
                auditDao.log(req.userId(), "ORDER_FILLED",
                        req.side() + " " + req.quantity() + " " + stock.getSymbol() + " (" + prod + ") @ INR " + execPrice);
            }
            notifyTradeListeners(outcome.record());
            return outcome.record();
        } catch (InsufficientFundsException | InsufficientSharesException domainFailure) {
            recordRejectedAttempt(req, cachedAccount.getUsername(), stock.getSymbol(),
                    execPrice, totalAmount, threadName, domainFailure.getMessage(), now);
            throw domainFailure;
        }
    }

    private record TradeOutcome(TransactionRecord record, BigDecimal updatedCashBalance) {
    }

    private TradeOutcome applyTradeInDatabase(
            Connection conn,
            TradeRequest req,
            String username,
            String symbol,
            ProductType prod,
            OrderValidity validity,
            BigDecimal execPrice,
            ChargesBreakdown charges,
            String threadName,
            Instant now
    ) throws SQLException, MarketException {
        UserAccount dbUser = userDao.findById(conn, req.userId())
                .orElseThrow(() -> new UserNotFoundException(req.userId()));
        Optional<PortfolioDao.HoldingRow> existingOpt = portfolioDao.findHolding(conn, req.userId(), symbol);

        BigDecimal totalAmount = charges.grossAmount();
        BigDecimal netAmount = charges.netAmount();
        BigDecimal newCash;
        BigDecimal realizedPnl = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        if (req.side() == OrderSide.BUY) {
            BigDecimal available = dbUser.getAvailableCash();
            if (available.compareTo(netAmount) < 0) {
                throw new InsufficientFundsException(netAmount, available);
            }
            newCash = dbUser.getCashBalance().subtract(netAmount).setScale(2, RoundingMode.HALF_UP);
            userDao.updateCashBalance(conn, req.userId(), newCash);

            int prevQty = existingOpt.map(PortfolioDao.HoldingRow::quantity).orElse(0);
            BigDecimal prevAvg = existingOpt.map(PortfolioDao.HoldingRow::avgCostBasis).orElse(BigDecimal.ZERO);
            int newQty = prevQty + req.quantity();
            BigDecimal totalPrevCost = prevAvg.multiply(BigDecimal.valueOf(prevQty));
            BigDecimal newAvg = totalPrevCost.add(totalAmount)
                    .divide(BigDecimal.valueOf(newQty), 4, RoundingMode.HALF_UP);
            portfolioDao.upsertHolding(conn, req.userId(), symbol, newQty, newAvg, now);

            if (prod == ProductType.CNC) {
                BigDecimal unitCostWithFees = netAmount.divide(BigDecimal.valueOf(req.quantity()), 4, RoundingMode.HALF_UP);
                taxLotDao.insertLot(conn, req.userId(), symbol, req.quantity(), unitCostWithFees, now);
            }
        } else {
            int availShares = existingOpt.map(PortfolioDao.HoldingRow::availableQuantity).orElse(0);
            if (availShares < req.quantity()) {
                throw new InsufficientSharesException(symbol, req.quantity(), availShares);
            }
            PortfolioDao.HoldingRow holding = existingOpt.get();
            newCash = dbUser.getCashBalance().add(netAmount).setScale(2, RoundingMode.HALF_UP);
            userDao.updateCashBalance(conn, req.userId(), newCash);

            realizedPnl = execPrice.subtract(holding.avgCostBasis())
                    .multiply(BigDecimal.valueOf(req.quantity()))
                    .subtract(charges.totalCharges())
                    .setScale(2, RoundingMode.HALF_UP);

            int remainingQty = holding.quantity() - req.quantity();
            if (remainingQty == 0) {
                portfolioDao.deleteHolding(conn, req.userId(), symbol);
            } else {
                portfolioDao.upsertHolding(conn, req.userId(), symbol, remainingQty, holding.reservedQuantity(),
                        holding.avgCostBasis(), now);
            }
            if (prod == ProductType.CNC) {
                consumeTaxLotsFifo(conn, req.userId(), symbol, req.quantity());
            }
        }

        String note = req.orderType() == OrderType.LIMIT && req.limitPrice() != null
                ? String.format("Filled %s LIMIT @ INR %s (limit %s, fees %s)",
                        prod, execPrice.toPlainString(), req.limitPrice().toPlainString(), charges.totalCharges().toPlainString())
                : String.format("Filled %s MARKET @ INR %s (fees %s)",
                        prod, execPrice.toPlainString(), charges.totalCharges().toPlainString());

        TransactionRecord saved = transactionDao.insert(conn, new TransactionRecord(
                0L,
                req.userId(),
                username,
                symbol,
                req.side(),
                req.orderType(),
                prod,
                validity,
                req.quantity(),
                req.limitPrice(),
                execPrice,
                totalAmount,
                realizedPnl,
                charges,
                netAmount,
                OrderStatus.FILLED,
                threadName,
                note,
                now
        ));
        return new TradeOutcome(saved, newCash);
    }

    private void consumeTaxLotsFifo(Connection conn, long userId, String symbol, int qtyToConsume) throws SQLException {
        int remaining = qtyToConsume;
        List<TaxLot> openLots = taxLotDao.findOpenLotsFifo(conn, userId, symbol);
        for (TaxLot lot : openLots) {
            if (remaining <= 0) break;
            int take = Math.min(remaining, lot.remainingQty());
            taxLotDao.updateRemainingQty(conn, lot.id(), lot.remainingQty() - take);
            remaining -= take;
        }
    }

    private void recordRejectedAttempt(
            TradeRequest req,
            String username,
            String symbol,
            BigDecimal quotedPrice,
            BigDecimal attemptedAmount,
            String threadName,
            String reason,
            Instant now
    ) {
        try {
            TransactionRecord rejected = db.inTransaction(conn -> transactionDao.insert(conn, new TransactionRecord(
                    0L,
                    req.userId(),
                    username,
                    symbol,
                    req.side(),
                    req.orderType(),
                    req.effectiveProduct(),
                    req.effectiveValidity(),
                    req.quantity(),
                    req.limitPrice(),
                    quotedPrice,
                    attemptedAmount,
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    ChargesBreakdown.zero(attemptedAmount),
                    attemptedAmount,
                    OrderStatus.REJECTED,
                    threadName,
                    reason,
                    now
            )));
            fileService.appendTradeAuditLog(rejected);
            notifyTradeListeners(rejected);
        } catch (MarketException ignored) {
            // Rejection audit logging is best-effort.
        }
    }

    public TransactionRecord cancelPendingOrder(long orderId, long userId) throws MarketException {
        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cached = getOrLoadUser(userId);
            TransactionRecord updated = db.inTransaction(conn -> cancelPendingLocked(conn, orderId, userId, cached, "Cancelled by trader"));
            fileService.appendTradeAuditLog(updated);
            auditDao.log(userId, "ORDER_CANCELLED", "Cancelled order #" + orderId);
            notifyTradeListeners(updated);
            return updated;
        } finally {
            uLock.unlock();
        }
    }

    private TransactionRecord cancelPendingLocked(
            Connection conn, long orderId, long userId, UserAccount cached, String cancelNote)
            throws SQLException, InvalidOrderException, UserNotFoundException {
        TransactionRecord existing = transactionDao.findById(conn, orderId)
                .orElseThrow(() -> new InvalidOrderException("Order #" + orderId + " not found"));
        if (existing.userId() != userId) {
            throw new InvalidOrderException("Order #" + orderId + " does not belong to trader #" + userId);
        }
        if (existing.status() != OrderStatus.PENDING) {
            throw new InvalidOrderException("Only PENDING limit orders can be cancelled (current: " + existing.status() + ")");
        }
        Instant now = Instant.now();
        BigDecimal zero = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        int count = transactionDao.updateOrderStatus(
                conn, orderId, OrderStatus.PENDING, OrderStatus.CANCELLED,
                null, zero, zero, ChargesBreakdown.zero(zero), zero,
                Thread.currentThread().getName(), cancelNote, now);
        if (count == 0) {
            throw new InvalidOrderException("Order #" + orderId + " was already processed");
        }
        if (existing.side() == OrderSide.BUY && existing.reservedAmount() != null
                && existing.reservedAmount().compareTo(BigDecimal.ZERO) > 0) {
            UserAccount dbUser = userDao.findById(conn, userId).orElseThrow(() -> new UserNotFoundException(userId));
            BigDecimal nextRes = dbUser.getReservedCash().subtract(existing.reservedAmount()).max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            userDao.updateReservedCash(conn, userId, nextRes);
            if (cached != null) cached.setReservedCash(nextRes);
        } else if (existing.side() == OrderSide.SELL) {
            Optional<PortfolioDao.HoldingRow> holdingOpt = portfolioDao.findHolding(conn, userId, existing.symbol());
            if (holdingOpt.isPresent()) {
                int nextResQty = Math.max(0, holdingOpt.get().reservedQuantity() - existing.quantity());
                portfolioDao.updateReservedQuantity(conn, userId, existing.symbol(), nextResQty);
            }
        }
        return transactionDao.findById(conn, orderId).orElseThrow();
    }

    public TransactionRecord modifyPendingOrder(
            long orderId, long userId, Integer newQty, BigDecimal newLimitPrice) throws MarketException {
        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cachedAccount = getOrLoadUser(userId);
            TransactionRecord updated = db.inTransaction(conn -> {
                TransactionRecord existing = transactionDao.findById(conn, orderId)
                        .orElseThrow(() -> new InvalidOrderException("Order #" + orderId + " not found"));
                if (existing.userId() != userId) {
                    throw new InvalidOrderException("Order #" + orderId + " does not belong to trader #" + userId);
                }
                if (existing.status() != OrderStatus.PENDING) {
                    throw new InvalidOrderException("Only PENDING orders can be modified");
                }
                int qty = (newQty != null && newQty > 0) ? newQty : existing.quantity();
                if (qty > 1_000_000) {
                    throw new InvalidOrderException("Order quantity exceeds maximum of 1,000,000");
                }
                BigDecimal targetPrice = newLimitPrice != null
                        ? newLimitPrice.setScale(2, RoundingMode.HALF_UP)
                        : existing.limitPrice();

                Stock stock = market.getStock(existing.symbol());
                validatePriceBands(new TradeRequest(userId, existing.symbol(), existing.side(),
                        existing.orderType(), qty, targetPrice, existing.productType(), existing.validity()), stock);

                BigDecimal checkPrice = targetPrice != null ? targetPrice
                        : (existing.side() == OrderSide.BUY ? stock.getCurrentAsk() : stock.getCurrentBid());
                MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
                BigDecimal newReserve = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                if (existing.side() == OrderSide.BUY) {
                    ChargesBreakdown est = chargesCalculator.calculate(
                            OrderSide.BUY, existing.productType(), stock.getExchange(), checkPrice, qty, rules);
                    newReserve = est.netAmount();
                    UserAccount dbUser = userDao.findById(conn, userId).orElseThrow(() -> new UserNotFoundException(userId));
                    BigDecimal oldRes = existing.reservedAmount() != null ? existing.reservedAmount() : BigDecimal.ZERO;
                    BigDecimal freePlusOld = dbUser.getAvailableCash().add(oldRes);
                    if (freePlusOld.compareTo(newReserve) < 0) {
                        throw new InsufficientFundsException(newReserve, freePlusOld);
                    }
                    BigDecimal nextRes = dbUser.getReservedCash().subtract(oldRes).add(newReserve).max(BigDecimal.ZERO)
                            .setScale(2, RoundingMode.HALF_UP);
                    userDao.updateReservedCash(conn, userId, nextRes);
                    cachedAccount.setReservedCash(nextRes);
                } else {
                    Optional<PortfolioDao.HoldingRow> holdingOpt = portfolioDao.findHolding(conn, userId, existing.symbol());
                    if (holdingOpt.isEmpty()) {
                        throw new InsufficientSharesException(existing.symbol(), qty, 0);
                    }
                    PortfolioDao.HoldingRow holding = holdingOpt.get();
                    int availPlusOld = holding.availableQuantity() + existing.quantity();
                    if (availPlusOld < qty) {
                        throw new InsufficientSharesException(existing.symbol(), qty, availPlusOld);
                    }
                    int nextResQty = Math.max(0, holding.reservedQuantity() - existing.quantity() + qty);
                    portfolioDao.updateReservedQuantity(conn, userId, existing.symbol(), nextResQty);
                }

                String note = String.format("Modified %s %s: qty=%d%s",
                        existing.orderType(), existing.side(), qty,
                        targetPrice != null ? " @ INR " + targetPrice.toPlainString() : "");
                int rows = transactionDao.modifyPendingOrder(conn, orderId, userId, qty, targetPrice, newReserve, note);
                if (rows == 0) {
                    throw new InvalidOrderException("Order #" + orderId + " could not be modified");
                }
                return transactionDao.findById(conn, orderId).orElseThrow();
            });
            fileService.appendTradeAuditLog(updated);
            auditDao.log(userId, "ORDER_MODIFIED", "Modified order #" + orderId);
            notifyTradeListeners(updated);
            return updated;
        } finally {
            uLock.unlock();
        }
    }

    private void scheduleLimitOrderCheck(List<String> updatedSymbols) {
        if (!market.isRunning()) {
            return;
        }
        limitOrderWorker.submit(() -> processPendingLimitOrders());
    }

    /** Matches and executes all triggered pending LIMIT, STOP_LOSS, and open-market AMO orders. */
    public void processPendingLimitOrders() {
        List<TransactionRecord> pending;
        try {
            pending = transactionDao.findPendingLimitOrders();
        } catch (PersistenceException ex) {
            return;
        }
        if (pending.isEmpty()) {
            return;
        }
        boolean allowAmo = market.getExchangeSessionStatus().exchangeOpen();

        for (TransactionRecord order : pending) {
            Stock stock;
            try {
                stock = market.getStock(order.symbol());
            } catch (StockNotFoundException ex) {
                continue;
            }
            BigDecimal currentPrice = stock.getCurrentPrice();
            if (!isTriggered(order.orderType(), order.side(), order.limitPrice(), currentPrice, allowAmo)) {
                continue;
            }

            ReentrantLock uLock = lockForUser(order.userId());
            ReentrantLock sLock = lockForStock(order.symbol());
            uLock.lock();
            try {
                sLock.lock();
                try {
                    tryMatchSinglePendingOrder(order.id(), order.userId(), stock, allowAmo);
                } finally {
                    sLock.unlock();
                }
            } finally {
                uLock.unlock();
            }
        }
    }

    /** Executes all queued Advance (AMO) orders for a trader on demand (simulating market open). */
    public List<TransactionRecord> executeQueuedAmoOrders(long userId) throws MarketException {
        List<TransactionRecord> pending = transactionDao.findByUser(userId, null, "PENDING", 200);
        List<TransactionRecord> processed = new ArrayList<>();
        for (TransactionRecord order : pending) {
            if (order.orderType() != OrderType.AMO) {
                continue;
            }
            Stock stock = market.getStock(order.symbol());
            ReentrantLock uLock = lockForUser(order.userId());
            ReentrantLock sLock = lockForStock(order.symbol());
            uLock.lock();
            try {
                sLock.lock();
                try {
                    TransactionRecord updated = tryMatchSinglePendingOrder(order.id(), order.userId(), stock, true);
                    if (updated != null) {
                        processed.add(updated);
                    }
                } finally {
                    sLock.unlock();
                }
            } finally {
                uLock.unlock();
            }
        }
        return processed;
    }

    private TransactionRecord tryMatchSinglePendingOrder(long orderId, long userId, Stock stock, boolean allowAmo) {
        try {
            UserAccount cachedAccount = getOrLoadUser(userId);
            BigDecimal ltp = stock.getCurrentPrice();
            Instant now = Instant.now();
            String threadName = Thread.currentThread().getName();

            TradeOutcome outcome = db.inTransaction(conn -> {
                Optional<TransactionRecord> freshOpt = transactionDao.findById(conn, orderId);
                if (freshOpt.isEmpty() || freshOpt.get().status() != OrderStatus.PENDING) {
                    return null;
                }
                TransactionRecord ord = freshOpt.get();
                if (!isTriggered(ord.orderType(), ord.side(), ord.limitPrice(), ltp, allowAmo)) {
                    return null;
                }
                BigDecimal rawSideQuote = ord.side() == OrderSide.BUY ? stock.getCurrentAsk() : stock.getCurrentBid();
                BigDecimal execPrice = rawSideQuote;
                if (ord.orderType() == OrderType.LIMIT && ord.limitPrice() != null) {
                    execPrice = ord.side() == OrderSide.BUY
                            ? rawSideQuote.min(ord.limitPrice())
                            : rawSideQuote.max(ord.limitPrice());
                }

                UserAccount dbUser = userDao.findById(conn, ord.userId())
                        .orElseThrow(() -> new UserNotFoundException(ord.userId()));
                Optional<PortfolioDao.HoldingRow> holdingOpt = portfolioDao.findHolding(conn, ord.userId(), ord.symbol());
                ProductType prod = ord.productType() != null ? ord.productType() : ProductType.CNC;
                MarketRulesConfig rules = marketConfigDao.getEffectiveRules(LocalDate.now(ZoneId.of("Asia/Kolkata")));
                ChargesBreakdown charges = chargesCalculator.calculate(
                        ord.side(), prod, stock.getExchange(), execPrice, ord.quantity(), rules);
                BigDecimal totalAmount = charges.grossAmount();
                BigDecimal netAmount = charges.netAmount();
                BigDecimal zero = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                if (ord.side() == OrderSide.BUY) {
                    BigDecimal releasedReserved = dbUser.getReservedCash()
                            .subtract(ord.reservedAmount() != null ? ord.reservedAmount() : BigDecimal.ZERO)
                            .max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
                    userDao.updateReservedCash(conn, ord.userId(), releasedReserved);
                    cachedAccount.setReservedCash(releasedReserved);

                    BigDecimal spendable = dbUser.getCashBalance().subtract(releasedReserved);
                    if (spendable.compareTo(netAmount) < 0) {
                        transactionDao.updateOrderStatus(conn, orderId, OrderStatus.PENDING, OrderStatus.REJECTED,
                                execPrice, totalAmount, zero, charges, netAmount,
                                threadName, ord.orderType() + " triggered but insufficient funds", now);
                        return new TradeOutcome(transactionDao.findById(conn, orderId).orElseThrow(), dbUser.getCashBalance());
                    }
                    BigDecimal newCash = dbUser.getCashBalance().subtract(netAmount).setScale(2, RoundingMode.HALF_UP);
                    userDao.updateCashBalance(conn, ord.userId(), newCash);
                    int prevQty = holdingOpt.map(PortfolioDao.HoldingRow::quantity).orElse(0);
                    BigDecimal prevAvg = holdingOpt.map(PortfolioDao.HoldingRow::avgCostBasis).orElse(BigDecimal.ZERO);
                    int prevResQty = holdingOpt.map(PortfolioDao.HoldingRow::reservedQuantity).orElse(0);
                    int newQty = prevQty + ord.quantity();
                    BigDecimal newAvg = prevAvg.multiply(BigDecimal.valueOf(prevQty)).add(totalAmount)
                            .divide(BigDecimal.valueOf(newQty), 4, RoundingMode.HALF_UP);
                    portfolioDao.upsertHolding(conn, ord.userId(), ord.symbol(), newQty, prevResQty, newAvg, now);
                    if (prod == ProductType.CNC) {
                        BigDecimal unitCost = netAmount.divide(BigDecimal.valueOf(ord.quantity()), 4, RoundingMode.HALF_UP);
                        taxLotDao.insertLot(conn, ord.userId(), ord.symbol(), ord.quantity(), unitCost, now);
                    }
                    transactionDao.updateOrderStatus(conn, orderId, OrderStatus.PENDING, OrderStatus.FILLED,
                            execPrice, totalAmount, zero, charges, netAmount,
                            threadName, String.format("Auto-filled %s %s BUY @ INR %s (fees %s)",
                                    prod, ord.orderType(), execPrice.toPlainString(), charges.totalCharges().toPlainString()), now);
                    return new TradeOutcome(transactionDao.findById(conn, orderId).orElseThrow(), newCash);
                } else {
                    int owned = holdingOpt.map(PortfolioDao.HoldingRow::quantity).orElse(0);
                    int prevResQty = holdingOpt.map(PortfolioDao.HoldingRow::reservedQuantity).orElse(0);
                    int nextResQty = Math.max(0, prevResQty - ord.quantity());
                    if (owned - nextResQty < ord.quantity()) {
                        if (holdingOpt.isPresent()) {
                            portfolioDao.updateReservedQuantity(conn, ord.userId(), ord.symbol(), nextResQty);
                        }
                        transactionDao.updateOrderStatus(conn, orderId, OrderStatus.PENDING, OrderStatus.REJECTED,
                                execPrice, totalAmount, zero, charges, netAmount,
                                threadName, ord.orderType() + " triggered but insufficient shares", now);
                        return new TradeOutcome(transactionDao.findById(conn, orderId).orElseThrow(), dbUser.getCashBalance());
                    }
                    PortfolioDao.HoldingRow holding = holdingOpt.get();
                    BigDecimal newCash = dbUser.getCashBalance().add(netAmount).setScale(2, RoundingMode.HALF_UP);
                    userDao.updateCashBalance(conn, ord.userId(), newCash);
                    BigDecimal realizedPnl = execPrice.subtract(holding.avgCostBasis())
                            .multiply(BigDecimal.valueOf(ord.quantity()))
                            .subtract(charges.totalCharges())
                            .setScale(2, RoundingMode.HALF_UP);
                    int rem = owned - ord.quantity();
                    if (rem == 0) {
                        portfolioDao.deleteHolding(conn, ord.userId(), ord.symbol());
                    } else {
                        portfolioDao.upsertHolding(conn, ord.userId(), ord.symbol(), rem, Math.min(nextResQty, rem),
                                holding.avgCostBasis(), now);
                    }
                    if (prod == ProductType.CNC) {
                        consumeTaxLotsFifo(conn, ord.userId(), ord.symbol(), ord.quantity());
                    }
                    transactionDao.updateOrderStatus(conn, orderId, OrderStatus.PENDING, OrderStatus.FILLED,
                            execPrice, totalAmount, realizedPnl, charges, netAmount,
                            threadName, String.format("Auto-filled %s %s SELL @ INR %s (fees %s)",
                                    prod, ord.orderType(), execPrice.toPlainString(), charges.totalCharges().toPlainString()), now);
                    return new TradeOutcome(transactionDao.findById(conn, orderId).orElseThrow(), newCash);
                }
            });

            if (outcome != null) {
                cachedAccount.setCashBalance(outcome.updatedCashBalance());
                if (outcome.record().status() == OrderStatus.FILLED) {
                    stock.recordTradedVolume(outcome.record().quantity());
                }
                fileService.appendTradeAuditLog(outcome.record());
                notifyTradeListeners(outcome.record());
                return outcome.record();
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    public PortfolioSummary getPortfolioSummary(long userId) throws MarketException {
        UserAccount user = userDao.getById(userId);
        accountCache.compute(userId, (id, existing) -> {
            if (existing == null) {
                return user;
            }
            existing.setCashBalance(user.getCashBalance());
            existing.setReservedCash(user.getReservedCash());
            existing.setRole(user.getRole());
            existing.setMustChangePassword(user.isMustChangePassword());
            return existing;
        });

        List<PortfolioDao.HoldingRow> rows = portfolioDao.findByUser(userId);
        Map<String, StockSnapshot> marketQuotes = new HashMap<>();
        for (StockSnapshot snap : market.getAllSnapshots()) {
            marketQuotes.put(snap.symbol(), snap);
        }

        List<PortfolioPosition> positions = new ArrayList<>(rows.size());
        BigDecimal investedValue = BigDecimal.ZERO;
        BigDecimal totalCostBasis = BigDecimal.ZERO;
        BigDecimal totalDayChange = BigDecimal.ZERO;
        BigDecimal prevDayPortfolioValue = BigDecimal.ZERO;

        for (PortfolioDao.HoldingRow row : rows) {
            StockSnapshot snap = marketQuotes.get(row.symbol());
            BigDecimal currentPrice = snap != null ? snap.currentPrice() : row.avgCostBasis();
            BigDecimal prevClose = snap != null ? snap.previousClose() : currentPrice;
            BigDecimal companyChange = snap != null ? snap.changeAmount() : BigDecimal.ZERO;
            String companyName = snap != null ? snap.companyName() : row.symbol();
            String sector = snap != null ? snap.sector() : "Equity";

            BigDecimal marketVal = currentPrice.multiply(BigDecimal.valueOf(row.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal prevVal = prevClose.multiply(BigDecimal.valueOf(row.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal costTotal = row.avgCostBasis().multiply(BigDecimal.valueOf(row.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal unrealized = marketVal.subtract(costTotal).setScale(2, RoundingMode.HALF_UP);
            BigDecimal unrealizedPct = costTotal.compareTo(BigDecimal.ZERO) > 0
                    ? unrealized.multiply(BigDecimal.valueOf(100)).divide(costTotal, 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            BigDecimal dayChangeVal = companyChange.multiply(BigDecimal.valueOf(row.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);

            investedValue = investedValue.add(marketVal);
            totalCostBasis = totalCostBasis.add(costTotal);
            totalDayChange = totalDayChange.add(dayChangeVal);
            prevDayPortfolioValue = prevDayPortfolioValue.add(prevVal);

            positions.add(new PortfolioPosition(
                    row.symbol(),
                    companyName,
                    sector,
                    row.quantity(),
                    row.reservedQuantity(),
                    row.availableQuantity(),
                    row.avgCostBasis().setScale(2, RoundingMode.HALF_UP),
                    currentPrice,
                    marketVal,
                    costTotal,
                    unrealized,
                    unrealizedPct,
                    dayChangeVal
            ));
        }

        BigDecimal cash = user.getCashBalance().setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalEquity = cash.add(investedValue).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalUnrealized = investedValue.subtract(totalCostBasis).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalUnrealizedPct = totalCostBasis.compareTo(BigDecimal.ZERO) > 0
                ? totalUnrealized.multiply(BigDecimal.valueOf(100)).divide(totalCostBasis, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal dayChangePct = prevDayPortfolioValue.compareTo(BigDecimal.ZERO) > 0
                ? totalDayChange.multiply(BigDecimal.valueOf(100)).divide(prevDayPortfolioValue, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal realized = transactionDao.sumRealizedPnlByUser(userId).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalChargesPaid = transactionDao.sumChargesByUser(userId).setScale(2, RoundingMode.HALF_UP);
        List<TransactionRecord> allTx = transactionDao.findAllByUserChronological(userId);
        double xirrPct = taxPnlService.computeXirrPercentFromTrades(allTx, investedValue);
        double benchmarkNiftyPct = resolveNiftyBenchmarkPercent();
        double alphaPct = Math.round((xirrPct - benchmarkNiftyPct) * 100.0) / 100.0;

        List<TransactionRecord> pendingOrders = transactionDao.findByUser(userId, null, "PENDING", 100);

        return new PortfolioSummary(
                user.snapshot(),
                cash,
                investedValue.setScale(2, RoundingMode.HALF_UP),
                totalEquity,
                totalCostBasis.setScale(2, RoundingMode.HALF_UP),
                totalUnrealized,
                totalUnrealizedPct,
                realized,
                totalDayChange.setScale(2, RoundingMode.HALF_UP),
                dayChangePct,
                xirrPct,
                benchmarkNiftyPct,
                alphaPct,
                totalChargesPaid,
                positions,
                pendingOrders
        );
    }

    private double resolveNiftyBenchmarkPercent() {
        for (MarketIndexQuote idx : market.getMarketIndices()) {
            if ("^NSEI".equals(idx.symbol()) && idx.changePercent() != null) {
                return idx.changePercent().doubleValue();
            }
        }
        return 0.0;
    }

    public Optional<TransactionRecord> getTransactionById(long txId) throws PersistenceException {
        try (Connection conn = db.getConnection()) {
            return transactionDao.findById(conn, txId);
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading transaction #" + txId, ex);
        }
    }

    /** Auto square-off of open Intraday (MIS) positions at 3:15 PM IST or manual settlement trigger. */
    public List<TransactionRecord> squareOffOpenMisPositions() throws MarketException {
        List<TransactionRecord> squaredOff = new ArrayList<>();
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        LocalDate today = LocalDate.now(ist);

        for (UserAccount acc : userDao.findAll()) {
            long uid = acc.getId();
            List<TransactionRecord> userTx = transactionDao.findByUser(uid, null, "FILLED", 2000);
            Map<String, Integer> misNetBySymbol = new HashMap<>();
            for (TransactionRecord tx : userTx) {
                if (tx.productType() == ProductType.MIS && tx.timestamp().atZone(ist).toLocalDate().equals(today)) {
                    int delta = tx.side() == OrderSide.BUY ? tx.quantity() : -tx.quantity();
                    misNetBySymbol.merge(tx.symbol(), delta, Integer::sum);
                }
            }
            if (misNetBySymbol.isEmpty()) {
                continue;
            }
            List<PortfolioDao.HoldingRow> holdings = portfolioDao.findByUser(uid);
            Map<String, Integer> heldBySym = new HashMap<>();
            for (PortfolioDao.HoldingRow row : holdings) {
                heldBySym.put(row.symbol(), row.quantity());
            }

            for (Map.Entry<String, Integer> entry : misNetBySymbol.entrySet()) {
                int openMisQty = Math.min(entry.getValue(), heldBySym.getOrDefault(entry.getKey(), 0));
                if (openMisQty > 0) {
                    try {
                        TransactionRecord rec = submitOrder(new TradeRequest(
                                uid, entry.getKey(), OrderSide.SELL, OrderType.MARKET, openMisQty,
                                null, ProductType.MIS, OrderValidity.DAY), false);
                        auditDao.log(uid, "MIS_SQUARE_OFF",
                                "Auto squared off " + openMisQty + " MIS " + entry.getKey() + " @ INR " + rec.executedPrice());
                        squaredOff.add(rec);
                    } catch (MarketException ignored) {
                    }
                }
            }
        }
        return squaredOff;
    }

    /**
     * Builds the Groww-style Investment vs Current Portfolio Value series across 1D/1W/1M/1Y/5Y
     * using real historical price candles for the trader's current holdings.
     */
    public List<PortfolioHistoryPoint> getPortfolioInvestmentHistory(long userId, String uiRange)
            throws MarketException {
        PortfolioSummary summary = getPortfolioSummary(userId);
        List<PortfolioPosition> positions = summary.positions();
        if (positions.isEmpty()) {
            return List.of(new PortfolioHistoryPoint(
                    Instant.now(), "Now", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
        }

        Map<String, List<PriceTick>> seriesBySymbol = new HashMap<>();
        int maxPoints = 0;
        List<PriceTick> referenceSeries = null;
        for (PortfolioPosition pos : positions) {
            List<PriceTick> hist = market.getChartHistory(pos.symbol(), uiRange);
            seriesBySymbol.put(pos.symbol(), hist);
            if (hist.size() > maxPoints) {
                maxPoints = hist.size();
                referenceSeries = hist;
            }
        }
        if (maxPoints == 0 || referenceSeries == null) {
            return List.of();
        }

        int targetCount = Math.min(maxPoints, 60);
        BigDecimal totalInvested = summary.totalCostBasis();
        java.time.format.DateTimeFormatter fmt = "1D".equalsIgnoreCase(uiRange) || "1W".equalsIgnoreCase(uiRange)
                ? java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm").withZone(java.time.ZoneId.of("Asia/Kolkata"))
                : java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(java.time.ZoneId.of("Asia/Kolkata"));

        List<PortfolioHistoryPoint> points = new ArrayList<>(targetCount);
        for (int idx = 0; idx < targetCount; idx++) {
            double progress = targetCount == 1 ? 1.0 : (double) idx / (targetCount - 1);
            int refIndex = Math.min(referenceSeries.size() - 1, (int) Math.round(progress * (referenceSeries.size() - 1)));
            Instant ts = referenceSeries.get(refIndex).timestamp();

            BigDecimal portfolioVal = BigDecimal.ZERO;
            for (PortfolioPosition pos : positions) {
                List<PriceTick> ticks = seriesBySymbol.get(pos.symbol());
                BigDecimal unitPrice = pos.currentPrice();
                if (ticks != null && !ticks.isEmpty()) {
                    int posIdx = Math.min(ticks.size() - 1, (int) Math.round(progress * (ticks.size() - 1)));
                    unitPrice = (idx == targetCount - 1) ? pos.currentPrice() : ticks.get(posIdx).close();
                }
                portfolioVal = portfolioVal.add(unitPrice.multiply(BigDecimal.valueOf(pos.quantity())));
            }

            portfolioVal = portfolioVal.setScale(2, RoundingMode.HALF_UP);
            BigDecimal returns = portfolioVal.subtract(totalInvested).setScale(2, RoundingMode.HALF_UP);
            BigDecimal returnsPct = totalInvested.compareTo(BigDecimal.ZERO) > 0
                    ? returns.multiply(BigDecimal.valueOf(100)).divide(totalInvested, 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

            points.add(new PortfolioHistoryPoint(
                    ts,
                    fmt.format(ts),
                    totalInvested,
                    portfolioVal,
                    returns,
                    returnsPct
            ));
        }
        return points;
    }

    public List<TransactionRecord> getTransactions(long userId, String symbol, String status, int limit)
            throws PersistenceException {
        return transactionDao.findByUser(userId, symbol, status, limit);
    }

    // ==================== Named Watchlists ====================

    public List<WatchlistRecord> getWatchlists(long userId) throws MarketException {
        getOrLoadUser(userId);
        List<WatchlistRecord> lists = watchlistDao.findByUser(userId);
        if (lists.isEmpty()) {
            watchlistDao.createWatchlist(userId, "My Watchlist");
            lists = watchlistDao.findByUser(userId);
        }
        return lists;
    }

    public WatchlistRecord createWatchlist(long userId, String name) throws MarketException {
        getOrLoadUser(userId);
        if (name == null || name.isBlank() || name.trim().length() > 40) {
            throw new InvalidOrderException("Watchlist name must be 1 to 40 characters");
        }
        return watchlistDao.createWatchlist(userId, name);
    }

    public List<WatchlistRecord> addToWatchlist(long watchlistId, long userId, String symbol) throws MarketException {
        market.getStock(symbol);
        watchlistDao.addSymbol(watchlistId, userId, Stock.normalizeSymbol(symbol));
        return getWatchlists(userId);
    }

    public List<WatchlistRecord> removeFromWatchlist(long watchlistId, long userId, String symbol) throws MarketException {
        watchlistDao.removeSymbol(watchlistId, userId, Stock.normalizeSymbol(symbol));
        return getWatchlists(userId);
    }

    public List<WatchlistRecord> deleteWatchlist(long watchlistId, long userId) throws MarketException {
        List<WatchlistRecord> current = getWatchlists(userId);
        if (current.size() <= 1) {
            throw new InvalidOrderException("At least one default watchlist must remain");
        }
        watchlistDao.deleteWatchlist(watchlistId, userId);
        return getWatchlists(userId);
    }

    // ==================== Mutual Funds & SIP Plans ====================

    public List<MutualFundHolding> getMutualFundHoldings(long userId) throws MarketException {
        getOrLoadUser(userId);
        List<MutualFundDao.MfHoldingRow> rows = mutualFundDao.findHoldingsByUser(userId);
        List<MutualFundHolding> holdings = new ArrayList<>(rows.size());
        for (MutualFundDao.MfHoldingRow row : rows) {
            BigDecimal currentNav = mutualFundService.getFundDetail(row.schemeCode())
                    .map(MutualFundInfo::nav)
                    .orElse(row.avgNav());
            BigDecimal currentVal = currentNav.multiply(row.units()).setScale(2, RoundingMode.HALF_UP);
            BigDecimal returns = currentVal.subtract(row.investedAmount()).setScale(2, RoundingMode.HALF_UP);
            BigDecimal returnsPct = row.investedAmount().compareTo(BigDecimal.ZERO) > 0
                    ? returns.multiply(BigDecimal.valueOf(100)).divide(row.investedAmount(), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            holdings.add(new MutualFundHolding(
                    row.schemeCode(), row.schemeName(), row.category(),
                    row.units(), row.avgNav(), currentNav,
                    row.investedAmount(), currentVal, returns, returnsPct
            ));
        }
        return holdings;
    }

    public List<SipPlan> getSipPlans(long userId) throws MarketException {
        getOrLoadUser(userId);
        return mutualFundDao.findSipsByUser(userId);
    }

    public MutualFundHolding investMutualFundLumpsum(long userId, String schemeCode, BigDecimal amount)
            throws MarketException {
        if (schemeCode == null || schemeCode.isBlank()) {
            throw new InvalidOrderException("Mutual fund schemeCode is required");
        }
        if (amount == null || amount.compareTo(new BigDecimal("100")) < 0) {
            throw new InvalidOrderException("Minimum mutual fund investment is INR 100");
        }
        MutualFundInfo fund = mutualFundService.getFundDetail(schemeCode.trim())
                .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme not found: " + schemeCode));
        BigDecimal scaledAmt = amount.setScale(2, RoundingMode.HALF_UP);

        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cached = getOrLoadUser(userId);
            BigDecimal newCash = applyMfInvestmentInDb(userId, fund, scaledAmt);
            cached.setCashBalance(newCash);
            return getMutualFundHoldings(userId).stream()
                    .filter(h -> h.schemeCode().equals(fund.schemeCode()))
                    .findFirst().orElseThrow();
        } finally {
            uLock.unlock();
        }
    }

    public List<MutualFundHolding> redeemMutualFund(long userId, String schemeCode, BigDecimal unitsToSell)
            throws MarketException {
        if (unitsToSell == null || unitsToSell.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("Redeem units must be positive");
        }
        MutualFundInfo fund = mutualFundService.getFundDetail(schemeCode.trim())
                .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme not found: " + schemeCode));

        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cached = getOrLoadUser(userId);
            BigDecimal updatedCash = db.inTransaction(conn -> {
                UserAccount dbUser = userDao.findById(conn, userId)
                        .orElseThrow(() -> new UserNotFoundException(userId));
                MutualFundDao.MfHoldingRow holding = mutualFundDao.findHolding(conn, userId, fund.schemeCode())
                        .orElseThrow(() -> new InvalidOrderException("No units held in " + fund.schemeName()));
                BigDecimal sellUnits = unitsToSell.setScale(4, RoundingMode.HALF_UP);
                if (holding.units().compareTo(sellUnits) < 0) {
                    throw new InvalidOrderException("Requested units exceed held units (" + holding.units() + ")");
                }
                BigDecimal payout = sellUnits.multiply(fund.nav()).setScale(2, RoundingMode.HALF_UP);
                BigDecimal newCash = dbUser.getCashBalance().add(payout).setScale(2, RoundingMode.HALF_UP);
                userDao.updateCashBalance(conn, userId, newCash);

                // Drain Mutual Fund FIFO lots and record realized MF capital gains
                Instant sellTs = Instant.now();
                BigDecimal remToMatch = sellUnits;
                for (MarketConfigDao.MfTaxLotRow lot : marketConfigDao.findOpenMfLotsFifo(conn, userId, fund.schemeCode())) {
                    if (remToMatch.compareTo(BigDecimal.ZERO) <= 0) break;
                    BigDecimal take = remToMatch.min(lot.remainingUnits()).setScale(4, RoundingMode.HALF_UP);
                    marketConfigDao.updateMfLotRemaining(conn, lot.id(), lot.remainingUnits().subtract(take));
                    BigDecimal buyVal = lot.costPerUnit().multiply(take).setScale(2, RoundingMode.HALF_UP);
                    BigDecimal sellVal = fund.nav().multiply(take).setScale(2, RoundingMode.HALF_UP);
                    long daysHeld = Math.max(0L, java.time.temporal.ChronoUnit.DAYS.between(lot.acquiredAt(), sellTs));
                    String mfCat = daysHeld >= 365 ? "MF_LTCG" : "MF_STCG";
                    marketConfigDao.insertMfCapitalGain(conn, userId, fund.schemeCode(), fund.schemeName(),
                            take, lot.acquiredAt(), sellTs, daysHeld, mfCat, buyVal, sellVal,
                            sellVal.subtract(buyVal).setScale(2, RoundingMode.HALF_UP));
                    remToMatch = remToMatch.subtract(take);
                }
                if (remToMatch.compareTo(new BigDecimal("0.0001")) >= 0) {
                    BigDecimal fallbackBuy = holding.avgNav().multiply(remToMatch).setScale(2, RoundingMode.HALF_UP);
                    BigDecimal fallbackSell = fund.nav().multiply(remToMatch).setScale(2, RoundingMode.HALF_UP);
                    marketConfigDao.insertMfCapitalGain(conn, userId, fund.schemeCode(), fund.schemeName(),
                            remToMatch, holding.updatedAt(), sellTs, 0L, "MF_STCG", fallbackBuy, fallbackSell,
                            fallbackSell.subtract(fallbackBuy).setScale(2, RoundingMode.HALF_UP));
                }

                BigDecimal remUnits = holding.units().subtract(sellUnits).setScale(4, RoundingMode.HALF_UP);
                if (remUnits.compareTo(new BigDecimal("0.0001")) < 0) {
                    mutualFundDao.deleteHolding(conn, userId, fund.schemeCode());
                } else {
                    BigDecimal remInvested = holding.avgNav().multiply(remUnits).setScale(2, RoundingMode.HALF_UP);
                    mutualFundDao.upsertHolding(conn, userId, fund.schemeCode(), fund.schemeName(), fund.category(),
                            remUnits, holding.avgNav(), remInvested, Instant.now());
                }
                auditDao.log(userId, "MF_REDEEM", "Redeemed " + sellUnits + " units of " + fund.schemeCode());
                return newCash;
            });
            cached.setCashBalance(updatedCash);
            return getMutualFundHoldings(userId);
        } finally {
            uLock.unlock();
        }
    }

    public SipPlan createSipPlan(long userId, String schemeCode, BigDecimal monthlyAmount, int sipDay, boolean executeFirstNow)
            throws MarketException {
        if (monthlyAmount == null || monthlyAmount.compareTo(new BigDecimal("100")) < 0) {
            throw new InvalidOrderException("Minimum SIP installment is INR 100");
        }
        if (sipDay < 1 || sipDay > 28) {
            throw new InvalidOrderException("SIP date must be between day 1 and 28 of the month");
        }
        MutualFundInfo fund = mutualFundService.getFundDetail(schemeCode.trim())
                .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme not found: " + schemeCode));
        BigDecimal scaledAmt = monthlyAmount.setScale(2, RoundingMode.HALF_UP);

        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cached = getOrLoadUser(userId);
            java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
            java.time.LocalDate nextDate = today.withDayOfMonth(Math.min(sipDay, 28));
            if (!nextDate.isAfter(today) || executeFirstNow) {
                nextDate = nextDate.plusMonths(1);
            }
            String nextRunStr = nextDate.toString();

            if (executeFirstNow) {
                BigDecimal newCash = applyMfInvestmentInDb(userId, fund, scaledAmt);
                cached.setCashBalance(newCash);
            }

            return db.inTransaction(conn -> mutualFundDao.insertSip(
                    conn, userId, fund.schemeCode(), fund.schemeName(),
                    scaledAmt, sipDay, executeFirstNow ? 1 : 0, "ACTIVE", nextRunStr, Instant.now()
            ));
        } finally {
            uLock.unlock();
        }
    }

    public SipPlan executeSipInstallment(long sipId, long userId) throws MarketException {
        ReentrantLock uLock = lockForUser(userId);
        uLock.lock();
        try {
            UserAccount cached = getOrLoadUser(userId);
            SipPlan plan = db.inTransaction(conn -> mutualFundDao.findSipById(conn, sipId)
                    .orElseThrow(() -> new InvalidOrderException("SIP plan #" + sipId + " not found")));
            if (plan.userId() != userId) {
                throw new InvalidOrderException("SIP plan does not belong to this Demat account");
            }
            if (!"ACTIVE".equalsIgnoreCase(plan.status())) {
                throw new InvalidOrderException("Resume this SIP plan before executing an installment");
            }
            MutualFundInfo fund = mutualFundService.getFundDetail(plan.schemeCode())
                    .orElseThrow(() -> new InvalidOrderException("Mutual fund scheme unavailable"));

            BigDecimal newCash = applyMfInvestmentInDb(userId, fund, plan.monthlyAmount());
            cached.setCashBalance(newCash);

            java.time.LocalDate next = java.time.LocalDate.parse(plan.nextRunDate()).plusMonths(1);
            return db.inTransaction(conn -> {
                mutualFundDao.updateSipInstallment(conn, sipId, plan.installmentsPaid() + 1, next.toString());
                return mutualFundDao.findSipById(conn, sipId).orElseThrow();
            });
        } finally {
            uLock.unlock();
        }
    }

    public List<SipPlan> updateSipStatus(long sipId, long userId, String status) throws MarketException {
        String clean = status == null ? "" : status.trim().toUpperCase();
        if (!List.of("ACTIVE", "PAUSED", "CANCELLED").contains(clean)) {
            throw new InvalidOrderException("Invalid SIP status: " + status);
        }
        mutualFundDao.updateSipStatus(sipId, userId, clean);
        return getSipPlans(userId);
    }

    private BigDecimal applyMfInvestmentInDb(long userId, MutualFundInfo fund, BigDecimal amount) throws MarketException {
        return db.inTransaction(conn -> {
            UserAccount dbUser = userDao.findById(conn, userId)
                    .orElseThrow(() -> new UserNotFoundException(userId));
            BigDecimal avail = dbUser.getAvailableCash();
            if (avail.compareTo(amount) < 0) {
                throw new InsufficientFundsException(amount, avail);
            }
            BigDecimal newCash = dbUser.getCashBalance().subtract(amount).setScale(2, RoundingMode.HALF_UP);
            userDao.updateCashBalance(conn, userId, newCash);

            Instant now = Instant.now();
            BigDecimal addedUnits = amount.divide(fund.nav(), 4, RoundingMode.HALF_UP);
            Optional<MutualFundDao.MfHoldingRow> existing = mutualFundDao.findHolding(conn, userId, fund.schemeCode());
            BigDecimal totalUnits = existing.map(h -> h.units().add(addedUnits)).orElse(addedUnits)
                    .setScale(4, RoundingMode.HALF_UP);
            BigDecimal totalInvested = existing.map(h -> h.investedAmount().add(amount)).orElse(amount)
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal avgNav = totalInvested.divide(totalUnits, 4, RoundingMode.HALF_UP);

            mutualFundDao.upsertHolding(conn, userId, fund.schemeCode(), fund.schemeName(),
                    fund.category(), totalUnits, avgNav, totalInvested, now);
            marketConfigDao.insertMfLot(conn, userId, fund.schemeCode(), fund.schemeName(),
                    fund.category(), addedUnits, fund.nav(), now);
            return newCash;
        });
    }

    // ==================== FIFO Tax P&L, Corporate Actions, Alerts, External Holdings & Goals ====================

    public TaxPnlReport getTaxPnlReport(long userId, String financialYear) throws MarketException {
        PortfolioSummary summary = getPortfolioSummary(userId);
        List<TransactionRecord> allTx = transactionDao.findAllByUserChronological(userId);
        List<TaxPnlReport.TaxMatchEntry> mfGains = marketConfigDao.findMfCapitalGainsByUser(userId);
        return taxPnlService.computeTaxReport(
                userId, financialYear, allTx, mfGains,
                summary.investedValue(), summary.benchmarkNiftyPercent(), marketConfigDao);
    }

    public List<CorporateAction> listCorporateActions() throws PersistenceException {
        return corporateActionDao.findAll();
    }

    public CorporateAction applyCorporateAction(long actionId) throws MarketException {
        CorporateAction action = corporateActionDao.findById(actionId)
                .orElseThrow(() -> new InvalidOrderException("Corporate action #" + actionId + " not found"));
        if (action.applied()) {
            throw new InvalidOrderException("Corporate action #" + actionId + " has already been applied");
        }

        List<UserAccount> users = userDao.findAll();
        Stock stock = market.getStock(action.symbol());
        Instant now = Instant.now();

        db.inTransaction(conn -> {
            for (UserAccount acc : users) {
                Optional<PortfolioDao.HoldingRow> holdingOpt = portfolioDao.findHolding(conn, acc.getId(), action.symbol());
                if (holdingOpt.isEmpty() || holdingOpt.get().quantity() <= 0) {
                    continue;
                }
                PortfolioDao.HoldingRow h = holdingOpt.get();
                if ("DIVIDEND".equalsIgnoreCase(action.actionType())) {
                    BigDecimal payout = action.ratioOrAmount().multiply(BigDecimal.valueOf(h.quantity()))
                            .setScale(2, RoundingMode.HALF_UP);
                    UserAccount freshUser = userDao.findById(conn, acc.getId()).orElseThrow();
                    BigDecimal newCash = freshUser.getCashBalance().add(payout).setScale(2, RoundingMode.HALF_UP);
                    userDao.updateCashBalance(conn, acc.getId(), newCash);
                    accountCache.computeIfPresent(acc.getId(), (id, cached) -> {
                        cached.setCashBalance(newCash);
                        return cached;
                    });
                    transactionDao.insert(conn, new TransactionRecord(
                            0L, acc.getId(), acc.getUsername(), action.symbol(),
                            OrderSide.SELL, OrderType.MARKET, ProductType.CNC, OrderValidity.DAY,
                            h.quantity(), null, action.ratioOrAmount(), payout, payout,
                            ChargesBreakdown.zero(payout), payout, OrderStatus.FILLED,
                            Thread.currentThread().getName(),
                            "DIVIDEND: INR " + action.ratioOrAmount().toPlainString() + "/sh on " + h.quantity() + " sh (" + action.exDate() + ")",
                            now
                    ));
                    auditDao.log(acc.getId(), "CORP_ACTION_DIVIDEND",
                            action.symbol() + " credited INR " + payout.toPlainString());
                } else if ("SPLIT".equalsIgnoreCase(action.actionType()) || "BONUS".equalsIgnoreCase(action.actionType())) {
                    int ratio = Math.max(1, action.ratioOrAmount().intValue());
                    int mult = "BONUS".equalsIgnoreCase(action.actionType()) ? (1 + ratio) : ratio;
                    int newQty = h.quantity() * mult;
                    BigDecimal newAvg = h.avgCostBasis().divide(BigDecimal.valueOf(mult), 4, RoundingMode.HALF_UP);
                    portfolioDao.upsertHolding(conn, acc.getId(), action.symbol(), newQty, newAvg, now);
                    taxLotDao.adjustLotsForSplitOrBonus(conn, acc.getId(), action.symbol(), mult, 1);
                    transactionDao.insert(conn, new TransactionRecord(
                            0L, acc.getId(), acc.getUsername(), action.symbol(),
                            OrderSide.BUY, OrderType.MARKET, ProductType.CNC, OrderValidity.DAY,
                            Math.max(0, newQty - h.quantity()), null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                            ChargesBreakdown.zero(BigDecimal.ZERO), BigDecimal.ZERO, OrderStatus.FILLED,
                            Thread.currentThread().getName(),
                            action.actionType().toUpperCase() + ": x" + mult + " (" + h.quantity() + " -> " + newQty + " sh, " + action.exDate() + ")",
                            now
                    ));
                    auditDao.log(acc.getId(), "CORP_ACTION_" + action.actionType(),
                            action.symbol() + " multiplier x" + mult + " (" + h.quantity() + " -> " + newQty + " sh)");
                }
            }
            corporateActionDao.markApplied(conn, actionId);
            return null;
        });

        if (!"DIVIDEND".equalsIgnoreCase(action.actionType())) {
            int ratio = Math.max(1, action.ratioOrAmount().intValue());
            int mult = "BONUS".equalsIgnoreCase(action.actionType()) ? (1 + ratio) : ratio;
            BigDecimal adjustedPrice = stock.getCurrentPrice()
                    .divide(BigDecimal.valueOf(mult), 2, RoundingMode.HALF_UP)
                    .max(BigDecimal.ONE);
            stock.applySimulatedTick(adjustedPrice, 0L, now);
        }

        return corporateActionDao.findById(actionId).orElse(action);
    }

    public PriceAlert createPriceAlert(long userId, String symbol, String conditionType, BigDecimal targetValue)
            throws MarketException {
        getOrLoadUser(userId);
        Stock stock = market.getStock(symbol);
        String cond = conditionType == null ? "ABOVE" : conditionType.trim().toUpperCase();
        if (!List.of("ABOVE", "BELOW", "PCT_CHANGE").contains(cond)) {
            throw new InvalidOrderException("Alert condition must be ABOVE, BELOW, or PCT_CHANGE");
        }
        if (targetValue == null || targetValue.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("Alert target threshold must be positive");
        }
        auditDao.log(userId, "ALERT_CREATED", stock.getSymbol() + " " + cond + " " + targetValue.toPlainString());
        return priceAlertDao.create(userId, stock.getSymbol(), cond, targetValue.setScale(2, RoundingMode.HALF_UP));
    }

    public List<PriceAlert> getPriceAlerts(long userId) throws MarketException {
        getOrLoadUser(userId);
        return priceAlertDao.findByUser(userId);
    }

    public List<PriceAlert> deletePriceAlert(long alertId, long userId) throws MarketException {
        priceAlertDao.delete(alertId, userId);
        return getPriceAlerts(userId);
    }

    public void evaluatePriceAlerts(List<StockSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) return;
        List<PriceAlert> active;
        try {
            active = priceAlertDao.findAllActive();
        } catch (PersistenceException ex) {
            return;
        }
        if (active.isEmpty()) return;

        Map<String, StockSnapshot> bySym = new HashMap<>(snapshots.size());
        for (StockSnapshot s : snapshots) {
            bySym.put(s.symbol(), s);
        }
        Instant now = Instant.now();
        for (PriceAlert alert : active) {
            StockSnapshot s = bySym.get(alert.symbol());
            if (s == null) continue;
            boolean hit = switch (alert.conditionType()) {
                case "BELOW" -> s.currentPrice().compareTo(alert.targetValue()) <= 0;
                case "PCT_CHANGE" -> s.changePercent().abs().compareTo(alert.targetValue()) >= 0;
                default -> s.currentPrice().compareTo(alert.targetValue()) >= 0;
            };
            if (hit && priceAlertDao.markTriggered(alert.id(), s.currentPrice(), now)) {
                PriceAlert triggered = new PriceAlert(
                        alert.id(), alert.userId(), alert.symbol(), alert.conditionType(),
                        alert.targetValue(), "TRIGGERED", s.currentPrice(), alert.createdAt(), now);
                auditDao.log(alert.userId(), "ALERT_TRIGGERED",
                        alert.symbol() + " hit " + s.currentPrice().toPlainString());
                try {
                    UserAccount targetUser = getOrLoadUser(alert.userId());
                    alertNotifier.dispatchOfflineAlert(targetUser, triggered);
                } catch (Exception ignored) {
                }
                for (Consumer<PriceAlert> listener : alertListeners) {
                    try {
                        listener.accept(triggered);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    public ExternalHolding addExternalHolding(
            long userId, String symbol, String brokerName, int quantity, BigDecimal avgBuyPrice, String buyDate)
            throws MarketException {
        getOrLoadUser(userId);
        if (quantity <= 0 || avgBuyPrice == null || avgBuyPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("External holding quantity and average price must be positive");
        }
        String normSym = Stock.normalizeSymbol(symbol);
        String broker = (brokerName == null || brokerName.isBlank()) ? "External Broker" : brokerName.trim();
        String date = (buyDate == null || buyDate.isBlank()) ? LocalDate.now(ZoneId.of("Asia/Kolkata")).toString() : buyDate.trim();
        ExternalAndGoalDao.ExternalRow row = externalGoalDao.addExternalHolding(
                userId, normSym, broker, quantity, avgBuyPrice.setScale(2, RoundingMode.HALF_UP), date);
        auditDao.log(userId, "EXTERNAL_HOLDING_ADDED", broker + ": " + normSym + " x" + quantity);
        return enrichExternalRow(row);
    }

    public List<ExternalHolding> getExternalHoldings(long userId) throws MarketException {
        getOrLoadUser(userId);
        List<ExternalAndGoalDao.ExternalRow> rows = externalGoalDao.findExternalByUser(userId);
        List<ExternalHolding> list = new ArrayList<>(rows.size());
        for (ExternalAndGoalDao.ExternalRow r : rows) {
            list.add(enrichExternalRow(r));
        }
        return list;
    }

    public List<ExternalHolding> importExternalHoldingsCsv(long userId, String csvContent, String defaultBroker)
            throws MarketException {
        getOrLoadUser(userId);
        List<MarketFileService.ExternalHoldingCsvRow> rows = fileService.parseExternalHoldingsCsv(csvContent, defaultBroker);
        for (MarketFileService.ExternalHoldingCsvRow row : rows) {
            externalGoalDao.addExternalHolding(userId, row.symbol(), row.brokerName(),
                    row.quantity(), row.avgBuyPrice(), row.buyDate());
        }
        auditDao.log(userId, "EXTERNAL_CSV_IMPORT", "Imported " + rows.size() + " external holdings");
        return getExternalHoldings(userId);
    }

    public List<ExternalHolding> deleteExternalHolding(long holdingId, long userId) throws MarketException {
        externalGoalDao.deleteExternal(holdingId, userId);
        return getExternalHoldings(userId);
    }

    private ExternalHolding enrichExternalRow(ExternalAndGoalDao.ExternalRow row) {
        BigDecimal curPrice;
        try {
            curPrice = market.getStock(row.symbol()).getCurrentPrice();
        } catch (StockNotFoundException ex) {
            curPrice = row.avgBuyPrice();
        }
        BigDecimal invested = row.avgBuyPrice().multiply(BigDecimal.valueOf(row.quantity())).setScale(2, RoundingMode.HALF_UP);
        BigDecimal mktVal = curPrice.multiply(BigDecimal.valueOf(row.quantity())).setScale(2, RoundingMode.HALF_UP);
        BigDecimal pnl = mktVal.subtract(invested).setScale(2, RoundingMode.HALF_UP);
        BigDecimal pct = invested.compareTo(BigDecimal.ZERO) > 0
                ? pnl.multiply(BigDecimal.valueOf(100)).divide(invested, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        return new ExternalHolding(row.id(), row.userId(), row.symbol(), row.brokerName(), row.quantity(),
                row.avgBuyPrice(), row.buyDate(), curPrice, mktVal, invested, pnl, pct, row.createdAt());
    }

    public FinancialGoal createFinancialGoal(
            long userId, String goalName, String category, BigDecimal targetAmount,
            int targetYears, double expectedReturnPct, BigDecimal currentSaved) throws MarketException {
        getOrLoadUser(userId);
        if (goalName == null || goalName.isBlank()) {
            throw new InvalidOrderException("Goal name is required");
        }
        if (targetAmount == null || targetAmount.compareTo(new BigDecimal("1000")) < 0) {
            throw new InvalidOrderException("Target corpus must be at least INR 1,000");
        }
        int years = Math.max(1, Math.min(targetYears, 50));
        double rate = Math.max(1.0, Math.min(expectedReturnPct, 30.0));
        BigDecimal saved = currentSaved != null ? currentSaved.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        // Compute required monthly SIP after compounding current savings
        double r = (rate / 100.0) / 12.0;
        int n = years * 12;
        double grownExisting = saved.doubleValue() * Math.pow(1.0 + r, n);
        double remainingTarget = Math.max(0.0, targetAmount.doubleValue() - grownExisting);
        double annuityFactor = ((Math.pow(1.0 + r, n) - 1.0) / r) * (1.0 + r);
        BigDecimal monthlySip = remainingTarget > 0 && annuityFactor > 0
                ? BigDecimal.valueOf(remainingTarget / annuityFactor).setScale(0, RoundingMode.CEILING)
                : BigDecimal.ZERO;

        return externalGoalDao.createGoal(userId, goalName, category == null || category.isBlank() ? "Wealth" : category,
                targetAmount.setScale(2, RoundingMode.HALF_UP), years, rate, monthlySip, saved);
    }

    public List<FinancialGoal> getFinancialGoals(long userId) throws MarketException {
        getOrLoadUser(userId);
        return externalGoalDao.findGoalsByUser(userId);
    }

    public List<FinancialGoal> deleteFinancialGoal(long goalId, long userId) throws MarketException {
        externalGoalDao.deleteGoal(goalId, userId);
        return getFinancialGoals(userId);
    }

    public List<SecurityAuditDao.SecurityAuditEntry> getSecurityAuditLog(long userId, int limit)
            throws PersistenceException {
        return auditDao.findByUser(userId, limit);
    }

    public void registerPushSubscription(long userId, String endpoint) throws MarketException {
        getOrLoadUser(userId);
        alertNotifier.registerPushSubscription(userId, endpoint);
    }

    public List<AlertNotification> getAlertNotifications(long userId, int limit) throws MarketException {
        getOrLoadUser(userId);
        return alertNotifier.getNotificationsForUser(userId, limit);
    }

    // ==================== Automated Schedulers (SIP Catch-Up, DAY Expiry, Ex-Date Corp Actions) ====================

    /** Auto-executes active SIP plans due on or before today IST (catching up across server downtime). */
    public List<SipPlan> processDueSips() {
        List<SipPlan> executed = new ArrayList<>();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        List<SipPlan> active;
        try {
            active = mutualFundDao.findAllActiveSips();
        } catch (PersistenceException ex) {
            return executed;
        }
        for (SipPlan plan : active) {
            LocalDate due;
            try {
                due = LocalDate.parse(plan.nextRunDate());
            } catch (Exception ex) {
                continue;
            }
            int safety = 0;
            while (!due.isAfter(today) && safety++ < 12) {
                try {
                    SipPlan updated = executeSipInstallment(plan.id(), plan.userId());
                    executed.add(updated);
                    auditDao.log(plan.userId(), "SIP_AUTO_EXECUTED",
                            plan.schemeCode() + " installment #" + updated.installmentsPaid() + " INR " + plan.monthlyAmount());
                    due = LocalDate.parse(updated.nextRunDate());
                } catch (MarketException ex) {
                    auditDao.log(plan.userId(), "SIP_DUE_SKIPPED", plan.schemeCode() + ": " + ex.getMessage());
                    break;
                }
            }
        }
        return executed;
    }

    /** Expires pending DAY-validity Limit/Stop-Loss orders at market close, freeing reserved funds/shares. */
    public List<TransactionRecord> expireDayOrders() {
        List<TransactionRecord> expired = new ArrayList<>();
        List<TransactionRecord> pending;
        try {
            pending = transactionDao.findPendingLimitOrders();
        } catch (PersistenceException ex) {
            return expired;
        }
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        for (TransactionRecord ord : pending) {
            if (ord.orderType() == OrderType.AMO || ord.validity() != OrderValidity.DAY) {
                continue;
            }
            if (ord.timestamp().atZone(ist).toLocalDate().isAfter(today)) {
                continue;
            }
            ReentrantLock uLock = lockForUser(ord.userId());
            uLock.lock();
            try {
                UserAccount cached = getOrLoadUser(ord.userId());
                TransactionRecord cancelled = db.inTransaction(conn -> cancelPendingLocked(
                        conn, ord.id(), ord.userId(), cached, "Expired at Exchange Close (DAY validity)"));
                fileService.appendTradeAuditLog(cancelled);
                auditDao.log(ord.userId(), "DAY_ORDER_EXPIRED", "Released reservation on DAY order #" + ord.id());
                notifyTradeListeners(cancelled);
                expired.add(cancelled);
            } catch (Exception ignored) {
            } finally {
                uLock.unlock();
            }
        }
        return expired;
    }

    /** Executes pending corporate actions (Dividends, Splits, Bonuses) whose ex_date <= today IST. */
    public List<CorporateAction> processDueCorporateActions() {
        List<CorporateAction> applied = new ArrayList<>();
        String todayStr = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        try {
            for (CorporateAction due : corporateActionDao.findDuePendingByExDate(todayStr)) {
                applied.add(applyCorporateAction(due.id()));
            }
        } catch (MarketException ignored) {
        }
        return applied;
    }

    // ==================== RBAC Admin Console Operations ====================

    public UserAccount.UserAccountSnapshot activateAdminRole(long userId, String inviteCode) throws MarketException {
        UserAccount user = getOrLoadUser(userId);
        byte[] supplied = (inviteCode == null ? "" : inviteCode.trim()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] expected = adminInviteCode.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!java.security.MessageDigest.isEqual(supplied, expected)) {
            auditDao.log(userId, "ADMIN_ACTIVATE_DENIED", "Invalid admin invite code attempt");
            throw new MarketException("FORBIDDEN", 403, "Invalid Admin invite code");
        }
        userDao.updateRole(userId, "ADMIN");
        user.setRole("ADMIN");
        auditDao.log(userId, "ADMIN_ACTIVATED", "Granted ADMIN console role via verified invite code");
        return user.snapshot();
    }

    public void setUserRoleDirect(long userId, String role) throws MarketException {
        UserAccount user = getOrLoadUser(userId);
        userDao.updateRole(userId, role);
        user.setRole(role);
    }

    public UserAccount.UserAccountSnapshot adminUnlockUser(long adminUserId, long targetUserId) throws MarketException {
        UserAccount target = getOrLoadUser(targetUserId);
        userDao.updateLoginSecurityState(targetUserId, 0, null, null);
        auditDao.log(adminUserId, "ADMIN_UNLOCK_USER", "Unlocked user #" + targetUserId + " (@" + target.getUsername() + ")");
        return userDao.getById(targetUserId).snapshot();
    }

    public CorporateAction adminCreateCorporateAction(
            long adminUserId, String symbol, String actionType, BigDecimal ratioOrAmount, String exDate, String description)
            throws MarketException {
        String normSym = Stock.normalizeSymbol(symbol);
        market.getStock(normSym);
        String cleanType = actionType == null ? "" : actionType.trim().toUpperCase();
        if (!List.of("DIVIDEND", "SPLIT", "BONUS").contains(cleanType)) {
            throw new InvalidOrderException("Corporate action type must be DIVIDEND, SPLIT, or BONUS");
        }
        if (ratioOrAmount == null || ratioOrAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidOrderException("Dividend amount / split ratio must be positive");
        }
        CorporateAction created = corporateActionDao.insert(normSym, cleanType, ratioOrAmount,
                exDate != null && !exDate.isBlank() ? exDate.trim() : LocalDate.now(ZoneId.of("Asia/Kolkata")).toString(),
                description != null && !description.isBlank() ? description.trim() : (cleanType + " on " + normSym));
        auditDao.log(adminUserId, "ADMIN_CORP_ACTION_ADDED", normSym + " " + cleanType + " " + ratioOrAmount);
        return created;
    }

    public List<CorporateAction> adminImportCorporateActionsCsv(long adminUserId, String csvContent) throws MarketException {
        List<MarketFileService.CorporateActionCsvRow> rows = fileService.parseCorporateActionsCsv(csvContent);
        List<CorporateAction> inserted = new ArrayList<>();
        for (var r : rows) {
            inserted.add(corporateActionDao.insert(r.symbol(), r.actionType(), r.ratioOrAmount(), r.exDate(), r.description()));
        }
        auditDao.log(adminUserId, "ADMIN_CORP_CSV_IMPORT", "Imported " + inserted.size() + " corporate actions");
        return inserted;
    }

    public MarketRulesConfig adminSaveMarketRules(long adminUserId, MarketRulesConfig config) throws MarketException {
        MarketRulesConfig saved = marketConfigDao.saveRuleRevision(config);
        auditDao.log(adminUserId, "ADMIN_RULES_UPDATED", "Added effective rules from " + saved.effectiveFrom());
        return saved;
    }

    public List<NseHoliday> adminUpsertHoliday(long adminUserId, String holidayDate, String description) throws MarketException {
        if (holidayDate == null || holidayDate.isBlank() || description == null || description.isBlank()) {
            throw new InvalidOrderException("Holiday date (YYYY-MM-DD) and description are required");
        }
        marketConfigDao.upsertHoliday(holidayDate, description);
        auditDao.log(adminUserId, "ADMIN_HOLIDAY_SAVED", holidayDate + " - " + description);
        return marketConfigDao.listHolidays();
    }

    public List<NseHoliday> adminDeleteHoliday(long adminUserId, String holidayDate) throws MarketException {
        marketConfigDao.deleteHoliday(holidayDate);
        auditDao.log(adminUserId, "ADMIN_HOLIDAY_REMOVED", holidayDate);
        return marketConfigDao.listHolidays();
    }

    public Map<String, Object> adminGetOverview() throws PersistenceException {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("users", listUsers());
        out.put("rulesHistory", marketConfigDao.listAllRules());
        out.put("holidays", marketConfigDao.listHolidays());
        out.put("corporateActions", corporateActionDao.findAll());
        out.put("auditLog", auditDao.findAllRecent(80));
        out.put("offlineNotifications", alertNotifier.getAllNotifications(60));
        return out;
    }

    public int getActiveLockCount() {
        return userLocks.size() + stockLocks.size();
    }

    private void notifyTradeListeners(TransactionRecord record) {
        for (TradeListener listener : tradeListeners) {
            try {
                listener.onTradeEvent(record);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void close() {
        limitOrderWorker.shutdownNow();
    }
}

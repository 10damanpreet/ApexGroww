# ApexGroww — Full-Stack Indian Stock Market, Mutual Fund & Demat Platform

A full-stack **Java 21 + React TypeScript** investing & paper-trading platform built on real-world **NSE / BSE / AMFI** rules: **HikariCP JDBC connection pooling**, **H2 / PostgreSQL schema migrations (V1–V6)**, **pending-order cash/share margin reservation**, **Bid/Ask spread execution**, **effective-dated fee & tax rule tables + NSE Holiday Calendar**, **unbounded Stock & Mutual Fund FIFO Tax P&L**, **OWASP PBKDF2 (600,000 iterations) + AES-256-GCM KYC + keyed HMAC + per-IP `429` rate limiting + Bearer RBAC (Admin Console)**, **Account Lifecycle & DPDP compliance**, **automated SIP/DAY/AMO/Ex-Date schedulers**, **offline Email/Web Push alerts**, **TradingView Lightweight Charts**, and **OpenPDF / FastExcel reporting**.

> **Disclaimer:** Paper trading & educational simulator. Live quotes may experience minor delays, and AI outputs are strictly educational — not SEBI-registered investment advice.

---

## Core Real-World Security, Correctness & Feature Architecture

### 1. Hardened Security, Account Lifecycle & DPDP Compliance (`security/`, `ApiServer`)
- **OWASP PBKDF2 (600,000 Iterations) & Password Policy (`PasswordHasher`)**: Hashes passwords with **PBKDF2WithHmacSHA256** (`600,000` iterations + 16-byte random salt), transparently rehashes legacy hashes on login, enforces minimum **8+ character** alphanumeric rules, and rejects common/username passwords.
- **Forced First-Login Reset (`must_change_password`)**: Legacy seeded accounts (`@arjun_sharma`, `@priya_nair`) upgraded with temporary migration password **`Apex@2026`** are flagged with `must_change_password = TRUE` and forced to set a unique strong password immediately upon first login.
- **Per-IP Rate Limiting (`HTTP 429`) + Lockout Guard**: Protects `/api/users/login`, `/api/users/forgot-password`, and `/api/auth/otp` with per-IP sliding-window throttling (`429`) to prevent victim account lockout DoS, backed by 5-attempt account lockouts (`HTTP 423`) and Admin unlock recovery.
- **AES-256-GCM Optional KYC & Keyed HMAC (`PanProtector`)**: PAN, phone, and email are **optional** under DPDP Act data minimization (with explicit user consent checkbox). When supplied, raw PAN is encrypted at rest via `AES/GCM/NoPadding`, fingerprinted via server-secret **`HmacSHA256`**, and masked (`ABCDE****F`) in APIs/logs.
- **Full Account Lifecycle & DPDP Tools**: Supports **Forgot Password (OTP recovery)**, **Change Password (with session rotation)**, **Logout All Devices**, **Export My Personal Data (DPDP JSON download)**, and **Permanently Delete Account** (cascading erasure).

### 2. Margin Reservation, Bid/Ask Realism, Config-Driven Rules & NSE Holidays
- **Strict Margin & Inventory Blocking**: Resting `LIMIT`, `STOP_LOSS`, and `AMO` orders atomically reserve net estimated cash (`users.reserved_cash` & `transactions.reserved_amount`) for `BUY`s and block shares (`portfolio_holdings.reserved_quantity`) for `SELL`s, preventing over-commitment across overlapping pending orders.
- **Realistic Bid/Ask Fills**: Market `BUY` orders fill at **Ask** and `SELL` orders fill at **Bid** (limit orders fill cleanly within user limit caps).
- **Effective-Dated Rules & NSE Holiday Calendar (`market_rules_config`, `nse_holidays`)**: Fee schedules, STCG/LTCG tax rates, ₹1.25L exemption, `±20%` circuit bands, `₹0.05` tick increments, and NSE market holidays live in database tables rather than hardcoded constants. Tax calculations resolve rates by each trade's sale date across financial years.
- **Daily Lifecycle Schedulers (`Main.java`)**: Automatically runs **due SIP catch-up** across downtime, **9:15 AM IST AMO open** passes, **3:15 PM IST MIS auto square-off**, **3:31 PM IST DAY-order close expiry** (freeing blocked funds/shares), **Ex-Date corporate action settlement**, and H2 ZIP backups.

### 3. Equity + Mutual Fund FIFO Tax P&L, Offline Alerts & RBAC Admin Console
- **Unbounded Equity + Mutual Fund FIFO Tax P&L (`TaxPnlService`, `MarketConfigDao`)**: Streams **full unbounded chronological trade history** (`findAllByUserChronological`), adjusts FIFO cost lots across `SPLIT:` / `BONUS:` ledger actions, tracks **`mf_tax_lots` & `mf_capital_gains`** on mutual fund redemptions, applies shared ₹1.25L Sec 112A LTCG exemption across Equity + Equity MFs, and computes Newton-Raphson XIRR vs NIFTY 50.
- **Offline Price Alerts (`AlertNotifier`, `EmailAndPushAlertNotifier`)**: Dispatches persistent Email & PWA Web Push notifications into `alert_notifications` whenever price rules trigger, even if browser tabs are closed.
- **RBAC Admin Console (`AdminConsoleView.tsx`)**: Invite-protected (`ADMIN` role; server logs one-time `ADM-*` invite code at startup, configurable via `ADMIN_INVITE_CODE`) admin dashboard for unlocking users, bulk CSV corporate action import, editing NSE holiday calendars, creating effective-dated tax/charge rules, triggering daily schedulers, and reviewing global audit logs & offline alert dispatches.

---

## Project Modules (`88` Main Java Classes, `19` Frontend Files, `6` Test Suites)

| Layer | Modules & Highlights | Count |
| --- | --- | --- |
| **Bootstrap & Config** | `Main`, `AppConfig`, `config.properties`, `Dockerfile` | 2 classes |
| **Domain Models** | `Asset`, `Tradable`, `Stock`, `UserAccount`, `ChargesBreakdown`, `MarketRulesConfig`, `NseHoliday`, `AlertNotification`, `TaxLot`, `TaxPnlReport`, `CorporateAction`, `PriceAlert`, `ExternalHolding`, `FinancialGoal`, `StockFundamentals`, `MutualFundInfo`/`Holding`, `SipPlan`, `WatchlistRecord`, `Order*` enums & snapshots | 39 classes |
| **Security & Exceptions** | `PasswordHasher` (600k PBKDF2), `PanProtector` (AES-GCM + HMAC), `OtpProvider`, `MockSmsOtpProvider`, `SessionManager`, `SecurityAuditDao`, `MarketException` hierarchy | 16 classes |
| **JDBC Pool, Migrations & DAOs** | `DatabaseManager` (HikariCP + backups), `SchemaMigrator` (`V1–V6`), `MarketConfigDao`, `UserDao`, `StockDao`, `PortfolioDao`, `TransactionDao`, `WatchlistDao`, `MutualFundDao`, `TaxLotDao`, `CorporateActionDao`, `PriceAlertDao`, `ExternalAndGoalDao` | 13 classes |
| **Trading, Tax & Market Engines** | `MarketSimulatorEngine`, `TradingService`, `ChargesCalculator`, `IndianEquityChargesCalculator`, `TaxPnlService`, `TechnicalAnalysisService`, `ConcurrencyStressService` | 7 classes |
| **Feeds, AI, Alerts, Exports & Web** | `MarketDataProvider`, `ResilientMarketDataProvider`, `YahooFinanceFeedClient`, `MutualFundService`, `CompanyNewsAndEventsService`, `GeminiAiService`, `MarketFileService`, `AlertNotifier`, `EmailAndPushAlertNotifier`, `ApiServer`, `SseBroadcaster` | 11 classes |
| **Frontend (`frontend/src/`)** | `App.tsx`, `api.ts`, `types.ts`, `DematOnboarding.tsx`, `TopBar.tsx`, `WatchlistPanel.tsx`, `PriceChart.tsx`, `OrderTicket.tsx`, `MarketScreenerView.tsx`, `MutualFundsView.tsx`, `HoldingsView.tsx`, `InvestmentChart.tsx`, `StatementsAndOrdersView.tsx`, `AdminConsoleView.tsx`, `Sparkline.tsx`, `chartHelpers.ts`, `format.ts`, `terminal.css`, `main.tsx` | 19 files |
| **JUnit 5 Verification** | `ApiServerIntegrationTest`, `DatabaseAndLimitOrderTest`, `FileHandlingTest`, `RealWorldTrustAndSecurityTest`, `StockAndModelTest`, `TradingConcurrencyTest` | 6 suites (12 tests) |

See [explained.pdf](explained.pdf) for the complete zero-code architecture, schema, workflow, and class reference.

---

## Building & Running

```powershell
# Quick launch (auto-builds if JAR missing, opens browser, prints Admin Invite Code in console)
.\start.bat
# or
.\run.ps1

# Full build & verification
cd frontend
npx tsc --noEmit
npm run build
cd ..
& "C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.1\plugins\maven-plugin\lib\maven3\bin\mvn.cmd" test package
```

### Legacy Account First Sign-In
For pre-existing local accounts (`@arjun_sharma`, `@priya_nair`) upgraded from pre-password versions, initial temporary credential is `Apex@2026`, and **ApexGroww enforces an immediate password change on first login** (`must_change_password = TRUE`).

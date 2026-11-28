package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.security.PanProtector;
import com.apexpulse.market.security.PasswordHasher;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

/**
 * Flyway-style deterministic SQL schema migrator supporting both H2 Database and PostgreSQL dialects.
 * Records every applied version idempotently in `schema_migrations`.
 */
public final class SchemaMigrator {
    private record Migration(int version, String description, List<String> statements) {
    }

    private SchemaMigrator() {
    }

    public static void migrate(Connection conn, boolean isPostgres) throws PersistenceException {
        try {
            ensureMigrationsTable(conn);
            for (Migration m : buildMigrations(isPostgres)) {
                if (!isApplied(conn, m.version())) {
                    try (Statement st = conn.createStatement()) {
                        for (String sql : m.statements()) {
                            st.execute(sql);
                        }
                    }
                    markApplied(conn, m.version(), m.description());
                }
            }
            if (!isApplied(conn, 5)) {
                migrateLegacyUsersWithoutPassword(conn);
                markApplied(conn, 5, "Seed salted PBKDF2 default credential & KYC defaults for pre-upgrade legacy accounts");
            }
            if (!isApplied(conn, 6)) {
                applyV6RealWorldHardeningAndTables(conn);
                markApplied(conn, 6, "Reserved order funds/shares, rules config, NSE holidays, MF lots, offline alerts, RBAC roles, forced legacy password reset");
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed executing database schema migrations", ex);
        }
    }

    private static void ensureMigrationsTable(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS schema_migrations (
                        version INT PRIMARY KEY,
                        description VARCHAR(200) NOT NULL,
                        applied_at TIMESTAMP WITH TIME ZONE NOT NULL
                    )
                    """);
        }
    }

    private static boolean isApplied(Connection conn, int version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM schema_migrations WHERE version = ?")) {
            ps.setInt(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void markApplied(Connection conn, int version, String description) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO schema_migrations (version, description, applied_at) VALUES (?, ?, ?)")) {
            ps.setInt(1, version);
            ps.setString(2, description);
            ps.setObject(3, DatabaseManager.toUtcOffset(Instant.now()));
            ps.executeUpdate();
        }
    }

    private static void migrateLegacyUsersWithoutPassword(Connection conn) throws SQLException {
        String selectSql = "SELECT id, pan_number, phone, demat_id, pin_hash, pan_fingerprint FROM users";
        String updateSql = """
                UPDATE users
                SET pan_number = ?, phone = ?, demat_id = ?, pin_hash = ?, pan_fingerprint = ?,
                    failed_attempts = 0, locked_until = NULL
                WHERE id = ?
                """;
        try (PreparedStatement sel = conn.prepareStatement(selectSql);
             PreparedStatement upd = conn.prepareStatement(updateSql);
             ResultSet rs = sel.executeQuery()) {
            while (rs.next()) {
                long id = rs.getLong("id");
                String pan = rs.getString("pan_number");
                String phone = rs.getString("phone");
                String demat = rs.getString("demat_id");
                String hash = rs.getString("pin_hash");
                String fp = rs.getString("pan_fingerprint");

                if (!isBlank(hash) && !isBlank(demat) && !isBlank(phone) && !isBlank(pan)) {
                    continue;
                }
                upd.setString(1, isBlank(pan) ? PanProtector.maskPan("ABCDE1234F") : pan);
                upd.setString(2, isBlank(phone) ? "9876543210" : phone);
                upd.setString(3, isBlank(demat) ? String.format("12081600%08d", 10_000_000L + id) : demat);
                upd.setString(4, isBlank(hash) ? PasswordHasher.hashPassword("Apex@2026") : hash);
                upd.setString(5, isBlank(fp) ? PanProtector.fingerprintPan("ABCDE1234F") : fp);
                upd.setLong(6, id);
                upd.executeUpdate();
            }
        }
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }

    private static void applyV6RealWorldHardeningAndTables(Connection conn) throws SQLException {
        List<String> ddl = List.of(
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS reserved_cash DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS role VARCHAR(16) NOT NULL DEFAULT 'USER'",
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE",
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS pan_encrypted VARCHAR(256) NOT NULL DEFAULT ''",
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS consent_given BOOLEAN NOT NULL DEFAULT TRUE",
                "ALTER TABLE users ADD COLUMN IF NOT EXISTS email VARCHAR(120) NOT NULL DEFAULT ''",
                "ALTER TABLE portfolio_holdings ADD COLUMN IF NOT EXISTS reserved_quantity INT NOT NULL DEFAULT 0",
                "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS reserved_amount DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                """
                CREATE TABLE IF NOT EXISTS mf_tax_lots (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    user_id BIGINT NOT NULL,
                    scheme_code VARCHAR(16) NOT NULL,
                    scheme_name VARCHAR(200) NOT NULL,
                    category VARCHAR(96) NOT NULL,
                    original_units DECIMAL(18, 4) NOT NULL,
                    remaining_units DECIMAL(18, 4) NOT NULL,
                    cost_per_unit DECIMAL(18, 4) NOT NULL,
                    acquired_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS mf_capital_gains (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    user_id BIGINT NOT NULL,
                    scheme_code VARCHAR(16) NOT NULL,
                    scheme_name VARCHAR(200) NOT NULL,
                    units_sold DECIMAL(18, 4) NOT NULL,
                    buy_date TIMESTAMP WITH TIME ZONE NOT NULL,
                    sell_date TIMESTAMP WITH TIME ZONE NOT NULL,
                    holding_days BIGINT NOT NULL,
                    tax_category VARCHAR(16) NOT NULL,
                    buy_value DECIMAL(18, 2) NOT NULL,
                    sell_value DECIMAL(18, 2) NOT NULL,
                    gain_or_loss DECIMAL(18, 2) NOT NULL,
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS market_rules_config (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    effective_from VARCHAR(16) NOT NULL,
                    cnc_brokerage_rate DECIMAL(10, 6) NOT NULL,
                    mis_brokerage_rate DECIMAL(10, 6) NOT NULL,
                    mis_brokerage_cap DECIMAL(10, 2) NOT NULL,
                    stt_delivery_rate DECIMAL(10, 6) NOT NULL,
                    stt_intraday_sell_rate DECIMAL(10, 6) NOT NULL,
                    exchange_txn_nse_rate DECIMAL(10, 7) NOT NULL,
                    exchange_txn_bse_rate DECIMAL(10, 7) NOT NULL,
                    sebi_turnover_rate DECIMAL(10, 7) NOT NULL,
                    stamp_duty_cnc_buy_rate DECIMAL(10, 6) NOT NULL,
                    stamp_duty_mis_buy_rate DECIMAL(10, 6) NOT NULL,
                    gst_rate DECIMAL(10, 4) NOT NULL,
                    dp_charge_cnc_sell DECIMAL(10, 2) NOT NULL,
                    stcg_tax_rate DECIMAL(10, 4) NOT NULL,
                    ltcg_tax_rate DECIMAL(10, 4) NOT NULL,
                    ltcg_exemption DECIMAL(18, 2) NOT NULL,
                    circuit_limit_pct DECIMAL(10, 4) NOT NULL,
                    tick_size DECIMAL(10, 2) NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS nse_holidays (
                    holiday_date VARCHAR(16) PRIMARY KEY,
                    description VARCHAR(160) NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS alert_notifications (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    user_id BIGINT NOT NULL,
                    channel VARCHAR(24) NOT NULL,
                    recipient VARCHAR(160) NOT NULL,
                    symbol VARCHAR(24) NOT NULL,
                    subject VARCHAR(200) NOT NULL,
                    message VARCHAR(512) NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS push_subscriptions (
                    user_id BIGINT NOT NULL,
                    endpoint VARCHAR(512) NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    PRIMARY KEY (user_id, endpoint),
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """
        );
        try (Statement st = conn.createStatement()) {
            for (String s : ddl) {
                st.execute(s);
            }
        }

        // Seed initial market rules config if empty
        try (PreparedStatement cnt = conn.prepareStatement("SELECT COUNT(*) FROM market_rules_config");
             ResultSet rs = cnt.executeQuery()) {
            if (rs.next() && rs.getLong(1) == 0) {
                try (PreparedStatement ins = conn.prepareStatement("""
                        INSERT INTO market_rules_config (
                            effective_from, cnc_brokerage_rate, mis_brokerage_rate, mis_brokerage_cap,
                            stt_delivery_rate, stt_intraday_sell_rate, exchange_txn_nse_rate, exchange_txn_bse_rate,
                            sebi_turnover_rate, stamp_duty_cnc_buy_rate, stamp_duty_mis_buy_rate, gst_rate,
                            dp_charge_cnc_sell, stcg_tax_rate, ltcg_tax_rate, ltcg_exemption, circuit_limit_pct, tick_size
                        ) VALUES ('2020-01-01', 0.0, 0.0005, 20.00, 0.001, 0.00025, 0.0000297, 0.0000325,
                                  0.000001, 0.00015, 0.00003, 0.18, 15.93, 0.20, 0.125, 125000.00, 0.20, 0.05)
                        """)) {
                    ins.executeUpdate();
                }
            }
        }

        // Seed official NSE trading holidays (2025/2026 Indian market schedule)
        String[][] holidays = {
                {"2026-01-26", "Republic Day"},
                {"2026-03-03", "Holi"},
                {"2026-03-20", "Id-Ul-Fitr (Ramzan Id)"},
                {"2026-03-26", "Shri Ram Navami"},
                {"2026-03-31", "Shri Mahavir Jayanti"},
                {"2026-04-03", "Good Friday"},
                {"2026-04-14", "Dr. Baba Saheb Ambedkar Jayanti"},
                {"2026-05-01", "Maharashtra Day"},
                {"2026-08-15", "Independence Day"},
                {"2026-10-02", "Mahatma Gandhi Jayanti"},
                {"2026-11-08", "Diwali Laxmi Pujan"},
                {"2026-11-24", "Guru Nanak Jayanti"},
                {"2026-12-25", "Christmas"}
        };
        try (PreparedStatement cnt = conn.prepareStatement("SELECT COUNT(*) FROM nse_holidays");
             ResultSet rs = cnt.executeQuery()) {
            if (rs.next() && rs.getLong(1) == 0) {
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO nse_holidays (holiday_date, description) VALUES (?, ?)")) {
                    for (String[] h : holidays) {
                        ins.setString(1, h[0]);
                        ins.setString(2, h[1]);
                        ins.addBatch();
                    }
                    ins.executeBatch();
                }
            }
        }

        // Flag any legacy users still holding the shared default Apex@2026 for mandatory reset at first sign-in
        try (PreparedStatement sel = conn.prepareStatement("SELECT id, pin_hash FROM users");
             PreparedStatement upd = conn.prepareStatement("UPDATE users SET must_change_password = TRUE WHERE id = ?");
             ResultSet rs = sel.executeQuery()) {
            while (rs.next()) {
                long uid = rs.getLong("id");
                String hash = rs.getString("pin_hash");
                if (hash != null && PasswordHasher.verify("Apex@2026", hash)) {
                    upd.setLong(1, uid);
                    upd.executeUpdate();
                }
            }
        }

        // Seed initial MF tax lots from any pre-existing MF holdings missing open lots
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    INSERT INTO mf_tax_lots (user_id, scheme_code, scheme_name, category, original_units, remaining_units, cost_per_unit, acquired_at)
                    SELECT m.user_id, m.scheme_code, m.scheme_name, m.category, m.units, m.units, m.avg_nav, m.updated_at
                    FROM mf_holdings m
                    WHERE m.units > 0
                      AND NOT EXISTS (
                          SELECT 1 FROM mf_tax_lots l WHERE l.user_id = m.user_id AND l.scheme_code = m.scheme_code AND l.remaining_units > 0
                      )
                    """);
        }
    }

    private static List<Migration> buildMigrations(boolean isPostgres) {
        String boolFalse = isPostgres ? "FALSE" : "FALSE";
        return List.of(
                new Migration(1, "Core users, stocks, holdings, transactions, and price_history tables", List.of(
                        """
                        CREATE TABLE IF NOT EXISTS users (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            username VARCHAR(64) NOT NULL UNIQUE,
                            display_name VARCHAR(120) NOT NULL,
                            pan_number VARCHAR(16) NOT NULL DEFAULT '',
                            phone VARCHAR(20) NOT NULL DEFAULT '',
                            demat_id VARCHAR(24) NOT NULL DEFAULT '',
                            pin_hash VARCHAR(256) NOT NULL DEFAULT '',
                            cash_balance DECIMAL(18, 2) NOT NULL CHECK (cash_balance >= 0),
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS stocks (
                            symbol VARCHAR(24) PRIMARY KEY,
                            company_name VARCHAR(128) NOT NULL,
                            sector VARCHAR(64) NOT NULL,
                            currency VARCHAR(8) NOT NULL DEFAULT 'INR',
                            exchange VARCHAR(24) NOT NULL DEFAULT 'NSE',
                            current_price DECIMAL(18, 2) NOT NULL CHECK (current_price > 0),
                            previous_close DECIMAL(18, 2) NOT NULL CHECK (previous_close > 0),
                            day_open DECIMAL(18, 2) NOT NULL CHECK (day_open > 0),
                            day_high DECIMAL(18, 2) NOT NULL CHECK (day_high > 0),
                            day_low DECIMAL(18, 2) NOT NULL CHECK (day_low > 0),
                            fifty_two_week_high DECIMAL(18, 2) NOT NULL DEFAULT 100.00,
                            fifty_two_week_low DECIMAL(18, 2) NOT NULL DEFAULT 100.00,
                            volume BIGINT NOT NULL,
                            volatility DOUBLE PRECISION NOT NULL,
                            drift DOUBLE PRECISION NOT NULL,
                            market_cap_billions DOUBLE PRECISION NOT NULL,
                            updated_at TIMESTAMP WITH TIME ZONE NOT NULL
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS portfolio_holdings (
                            user_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            quantity INT NOT NULL CHECK (quantity > 0),
                            avg_cost_basis DECIMAL(18, 4) NOT NULL CHECK (avg_cost_basis >= 0),
                            updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            PRIMARY KEY (user_id, symbol),
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
                            FOREIGN KEY (symbol) REFERENCES stocks(symbol) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS transactions (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            side VARCHAR(8) NOT NULL,
                            order_type VARCHAR(16) NOT NULL,
                            quantity INT NOT NULL CHECK (quantity >= 0),
                            limit_price DECIMAL(18, 2),
                            executed_price DECIMAL(18, 2),
                            total_amount DECIMAL(18, 2) NOT NULL,
                            realized_pnl DECIMAL(18, 2) NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            thread_name VARCHAR(120) NOT NULL,
                            note VARCHAR(512),
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
                            FOREIGN KEY (symbol) REFERENCES stocks(symbol) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS price_history (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            symbol VARCHAR(24) NOT NULL,
                            tick_time TIMESTAMP WITH TIME ZONE NOT NULL,
                            open_price DECIMAL(18, 2) NOT NULL,
                            high_price DECIMAL(18, 2) NOT NULL,
                            low_price DECIMAL(18, 2) NOT NULL,
                            close_price DECIMAL(18, 2) NOT NULL,
                            volume BIGINT NOT NULL,
                            FOREIGN KEY (symbol) REFERENCES stocks(symbol) ON DELETE CASCADE
                        )
                        """,
                        "CREATE INDEX IF NOT EXISTS idx_tx_user_time ON transactions(user_id, created_at DESC)",
                        "CREATE INDEX IF NOT EXISTS idx_tx_status ON transactions(status)",
                        "CREATE INDEX IF NOT EXISTS idx_price_hist_sym_time ON price_history(symbol, id DESC)"
                )),
                new Migration(2, "Watchlists, Mutual Funds, and Monthly SIP plans", List.of(
                        """
                        CREATE TABLE IF NOT EXISTS watchlists (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            name VARCHAR(64) NOT NULL,
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            UNIQUE (user_id, name),
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS watchlist_items (
                            watchlist_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            added_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            PRIMARY KEY (watchlist_id, symbol),
                            FOREIGN KEY (watchlist_id) REFERENCES watchlists(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS mf_holdings (
                            user_id BIGINT NOT NULL,
                            scheme_code VARCHAR(16) NOT NULL,
                            scheme_name VARCHAR(200) NOT NULL,
                            category VARCHAR(96) NOT NULL,
                            units DECIMAL(18, 4) NOT NULL CHECK (units > 0),
                            avg_nav DECIMAL(18, 4) NOT NULL,
                            invested_amount DECIMAL(18, 2) NOT NULL,
                            updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            PRIMARY KEY (user_id, scheme_code),
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS sip_plans (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            scheme_code VARCHAR(16) NOT NULL,
                            scheme_name VARCHAR(200) NOT NULL,
                            monthly_amount DECIMAL(18, 2) NOT NULL CHECK (monthly_amount >= 100),
                            sip_day INT NOT NULL CHECK (sip_day BETWEEN 1 AND 28),
                            installments_paid INT NOT NULL DEFAULT 0,
                            status VARCHAR(16) NOT NULL,
                            next_run_date VARCHAR(16) NOT NULL,
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """
                )),
                new Migration(3, "Security hardening, charges, CNC/MIS, FIFO tax lots, corp actions, alerts, external tracker, goals", List.of(
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS pan_number VARCHAR(16) NOT NULL DEFAULT ''",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS phone VARCHAR(20) NOT NULL DEFAULT ''",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS demat_id VARCHAR(24) NOT NULL DEFAULT ''",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS pin_hash VARCHAR(256) NOT NULL DEFAULT ''",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS pan_fingerprint VARCHAR(80) NOT NULL DEFAULT ''",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS failed_attempts INT NOT NULL DEFAULT 0",
                        "ALTER TABLE users ADD COLUMN IF NOT EXISTS locked_until TIMESTAMP WITH TIME ZONE",
                        "ALTER TABLE stocks ADD COLUMN IF NOT EXISTS currency VARCHAR(8) NOT NULL DEFAULT 'INR'",
                        "ALTER TABLE stocks ADD COLUMN IF NOT EXISTS exchange VARCHAR(24) NOT NULL DEFAULT 'NSE'",
                        "ALTER TABLE stocks ADD COLUMN IF NOT EXISTS fifty_two_week_high DECIMAL(18, 2) NOT NULL DEFAULT 100.00",
                        "ALTER TABLE stocks ADD COLUMN IF NOT EXISTS fifty_two_week_low DECIMAL(18, 2) NOT NULL DEFAULT 100.00",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS product_type VARCHAR(12) NOT NULL DEFAULT 'CNC'",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS validity VARCHAR(12) NOT NULL DEFAULT 'DAY'",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS brokerage DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS stt DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS gst DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS other_charges DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                        "ALTER TABLE transactions ADD COLUMN IF NOT EXISTS net_amount DECIMAL(18, 2) NOT NULL DEFAULT 0.00",
                        """
                        CREATE TABLE IF NOT EXISTS user_sessions (
                            token_hash VARCHAR(128) PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS security_audit_log (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT,
                            event_type VARCHAR(40) NOT NULL,
                            details VARCHAR(512) NOT NULL DEFAULT '',
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS tax_lots (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            original_qty INT NOT NULL CHECK (original_qty > 0),
                            remaining_qty INT NOT NULL CHECK (remaining_qty >= 0),
                            unit_cost_with_charges DECIMAL(18, 4) NOT NULL,
                            acquired_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS corporate_actions (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            symbol VARCHAR(24) NOT NULL,
                            action_type VARCHAR(20) NOT NULL,
                            ratio_or_amount DECIMAL(18, 4) NOT NULL,
                            ex_date VARCHAR(20) NOT NULL,
                            description VARCHAR(240) NOT NULL,
                            applied BOOLEAN NOT NULL DEFAULT FALSE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS price_alerts (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            condition_type VARCHAR(20) NOT NULL,
                            target_value DECIMAL(18, 2) NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            triggered_price DECIMAL(18, 2),
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            triggered_at TIMESTAMP WITH TIME ZONE,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS external_holdings (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            symbol VARCHAR(24) NOT NULL,
                            broker_name VARCHAR(64) NOT NULL,
                            quantity INT NOT NULL CHECK (quantity > 0),
                            avg_buy_price DECIMAL(18, 4) NOT NULL,
                            buy_date VARCHAR(20) NOT NULL,
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        """
                        CREATE TABLE IF NOT EXISTS financial_goals (
                            id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                            user_id BIGINT NOT NULL,
                            goal_name VARCHAR(96) NOT NULL,
                            category VARCHAR(48) NOT NULL,
                            target_amount DECIMAL(18, 2) NOT NULL,
                            target_years INT NOT NULL CHECK (target_years >= 1),
                            expected_return_pct DOUBLE PRECISION NOT NULL,
                            monthly_sip DECIMAL(18, 2) NOT NULL,
                            current_saved DECIMAL(18, 2) NOT NULL DEFAULT 0.00,
                            created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                        )
                        """,
                        "CREATE INDEX IF NOT EXISTS idx_audit_user ON security_audit_log(user_id, id DESC)",
                        "CREATE INDEX IF NOT EXISTS idx_lots_fifo ON tax_lots(user_id, symbol, acquired_at ASC)",
                        "CREATE INDEX IF NOT EXISTS idx_alerts_active ON price_alerts(status, symbol)"
                )),
                new Migration(4, "Backfill legacy net_amount and seed initial FIFO tax lots for pre-upgrade holdings", List.of(
                        """
                        UPDATE transactions
                        SET net_amount = total_amount
                        WHERE net_amount = 0 AND total_amount > 0
                          AND brokerage = 0 AND stt = 0 AND gst = 0 AND other_charges = 0
                        """,
                        """
                        INSERT INTO tax_lots (user_id, symbol, original_qty, remaining_qty, unit_cost_with_charges, acquired_at)
                        SELECT ph.user_id, ph.symbol, ph.quantity, ph.quantity, ph.avg_cost_basis, ph.updated_at
                        FROM portfolio_holdings ph
                        WHERE ph.quantity > 0
                          AND NOT EXISTS (
                              SELECT 1 FROM tax_lots tl
                              WHERE tl.user_id = ph.user_id AND tl.symbol = ph.symbol AND tl.remaining_qty > 0
                          )
                        """
                ))
        );
    }
}

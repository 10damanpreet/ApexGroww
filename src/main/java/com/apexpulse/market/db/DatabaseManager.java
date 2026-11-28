package com.apexpulse.market.db;

import com.apexpulse.market.exception.MarketException;
import com.apexpulse.market.exception.PersistenceException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Central HikariCP JDBC connection pool and versioned schema manager supporting both embedded H2
 * (default) and external PostgreSQL/MySQL databases via config.properties or JDBC URL overrides.
 */
public class DatabaseManager implements AutoCloseable {
    private final String jdbcUrl;
    private final boolean postgres;
    private final HikariDataSource pool;

    public DatabaseManager(String jdbcUrl) throws PersistenceException {
        this(jdbcUrl, jdbcUrl != null && jdbcUrl.startsWith("jdbc:postgresql:") ? "postgres" : "sa", "", 32);
    }

    public DatabaseManager(String jdbcUrl, String username, String password, int maxPoolSize)
            throws PersistenceException {
        this.jdbcUrl = jdbcUrl;
        this.postgres = jdbcUrl != null && jdbcUrl.toLowerCase().startsWith("jdbc:postgresql:");
        ensureDataDirForFileUrl(jdbcUrl);

        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl(jdbcUrl);
        hc.setUsername(username != null ? username : "");
        hc.setPassword(password != null ? password : "");
        hc.setMaximumPoolSize(Math.max(4, maxPoolSize));
        hc.setMinimumIdle(2);
        hc.setConnectionTimeout(8000);
        hc.setPoolName("ApexGrowwPool");
        this.pool = new HikariDataSource(hc);

        try (Connection conn = getConnection()) {
            SchemaMigrator.migrate(conn, postgres);
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to initialize database pool", ex);
        }
    }

    public boolean isPostgres() {
        return postgres;
    }

    private static void ensureDataDirForFileUrl(String url) {
        try {
            if (url != null && url.startsWith("jdbc:h2:file:")) {
                String pathPart = url.substring("jdbc:h2:file:".length()).split(";")[0];
                Path parent = Path.of(pathPart).toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public Connection getConnection() throws SQLException {
        return pool.getConnection();
    }

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection conn) throws Exception;
    }

    public <T> T inTransaction(SqlWork<T> work) throws MarketException {
        Connection conn = null;
        boolean previousAutoCommit = true;
        try {
            conn = pool.getConnection();
            previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            T result = work.execute(conn);
            conn.commit();
            return result;
        } catch (MarketException me) {
            rollbackQuietly(conn);
            throw me;
        } catch (SQLException sqle) {
            rollbackQuietly(conn);
            throw new PersistenceException("Database transaction failed: " + sqle.getMessage(), sqle);
        } catch (Exception ex) {
            rollbackQuietly(conn);
            throw new PersistenceException("Unexpected error inside database transaction", ex);
        } finally {
            if (conn != null) {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                }
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private static void rollbackQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
            }
        }
    }

    /** Creates an atomic compressed H2 backup snapshot inside data/backups/ cleanly when H2 is active. */
    public Path triggerBackup(Path backupDir) throws PersistenceException {
        try {
            Files.createDirectories(backupDir);
            String stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
            Path dest = backupDir.resolve("apexgroww_backup_" + stamp + ".zip").toAbsolutePath();
            if (!postgres && jdbcUrl.contains("jdbc:h2:")) {
                try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
                    st.execute("BACKUP TO '" + dest.toString().replace("\\", "/") + "'");
                }
            }
            return dest;
        } catch (Exception ex) {
            throw new PersistenceException("Scheduled database backup failed", ex);
        }
    }

    public DatabaseDiagnostics inspectDiagnostics() throws PersistenceException {
        List<String> tables = List.of("USERS", "STOCKS", "PORTFOLIO_HOLDINGS", "TRANSACTIONS",
                "PRICE_HISTORY", "PRICE_ALERTS", "TAX_LOTS", "SECURITY_AUDIT_LOG");
        Map<String, Long> tableCounts = new LinkedHashMap<>();
        try (Connection conn = getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String product = meta.getDatabaseProductName() + " " + meta.getDatabaseProductVersion();
            String driver = meta.getDriverName() + " " + meta.getDriverVersion();
            for (String table : tables) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM " + table);
                     ResultSet rs = ps.executeQuery()) {
                    tableCounts.put(table.toLowerCase(), rs.next() ? rs.getLong(1) : 0L);
                }
            }
            int active = pool.getHikariPoolMXBean() != null ? pool.getHikariPoolMXBean().getActiveConnections() : 0;
            return new DatabaseDiagnostics(product, driver, sanitizeJdbcUrl(jdbcUrl), active, tableCounts);
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to inspect database metadata", ex);
        }
    }

    private static String sanitizeJdbcUrl(String url) {
        if (url == null) return "";
        int semi = url.indexOf(';');
        return semi > 0 ? url.substring(0, semi) : url;
    }

    public static OffsetDateTime toUtcOffset(Instant instant) {
        return OffsetDateTime.ofInstant(instant != null ? instant : Instant.now(), ZoneOffset.UTC);
    }

    public static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime odt = rs.getObject(column, OffsetDateTime.class);
        return odt != null ? odt.toInstant() : Instant.now();
    }

    @Override
    public void close() {
        pool.close();
    }

    public record DatabaseDiagnostics(
            String databaseProduct,
            String jdbcDriver,
            String jdbcUrl,
            int activeConnections,
            Map<String, Long> tableRowCounts
    ) {
    }
}

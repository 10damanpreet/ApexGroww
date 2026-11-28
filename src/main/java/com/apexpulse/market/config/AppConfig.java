package com.apexpulse.market.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Properties;

/**
 * Loads application runtime settings cleanly from config.properties, environment variables,
 * and JVM system properties (supports H2 default or external PostgreSQL/MySQL JDBC URLs).
 */
public record AppConfig(
        Path dataDir,
        String jdbcUrl,
        String dbUsername,
        String dbPassword,
        int dbMaxPoolSize,
        Integer serverPort,
        boolean httpsEnabled,
        String keystorePath,
        String keystorePassword,
        int backupIntervalMinutes,
        int aiRateLimitPerMinute,
        boolean requireAuth,
        String adminInviteCode
) {
    private static final SecureRandom INVITE_RNG = new SecureRandom();
    public static AppConfig load(Path projectRoot, Integer explicitPort) {
        Properties props = new Properties();
        Path cfgFile = projectRoot.resolve("config.properties");
        if (Files.isRegularFile(cfgFile)) {
            try (InputStream in = Files.newInputStream(cfgFile)) {
                props.load(in);
            } catch (IOException ignored) {
            }
        }

        String dirRaw = firstNonBlank(
                System.getProperty("apexpulse.dataDir"),
                System.getenv("DATA_DIR"),
                "data"
        );
        Path dataDir = Path.of(dirRaw).toAbsolutePath().normalize();

        String defaultH2 = "jdbc:h2:file:" + dataDir.resolve("apexpulse_db").toString().replace("\\", "/")
                + ";DB_CLOSE_ON_EXIT=FALSE";
        String jdbcUrl = firstNonBlank(
                System.getProperty("apexpulse.jdbcUrl"),
                System.getenv("DB_URL"),
                props.getProperty("db.url"),
                defaultH2
        );

        String dbUser = firstNonBlank(
                System.getProperty("apexpulse.dbUser"),
                System.getenv("DB_USER"),
                props.getProperty("db.username"),
                jdbcUrl.startsWith("jdbc:postgresql:") ? "postgres" : "sa"
        );
        String dbPass = firstNonNull(
                System.getProperty("apexpulse.dbPassword"),
                System.getenv("DB_PASS"),
                props.getProperty("db.password"),
                ""
        );

        int maxPool = parseIntOr(props.getProperty("db.maxPoolSize"), 32);
        int propPort = parseIntOr(props.getProperty("server.port"), 0);
        Integer resolvedPort = explicitPort != null ? explicitPort : (propPort > 0 ? propPort : null);

        boolean https = Boolean.parseBoolean(firstNonBlank(
                System.getProperty("apexpulse.https"),
                props.getProperty("server.https.enabled"),
                "false"
        ));
        String ksPath = props.getProperty("server.https.keystorePath", "").trim();
        String ksPass = props.getProperty("server.https.keystorePassword", "");
        int backupMins = Math.max(5, parseIntOr(props.getProperty("backup.intervalMinutes"), 30));
        int aiLimit = Math.max(3, parseIntOr(props.getProperty("ai.rateLimitPerMinute"), 12));
        boolean auth = Boolean.parseBoolean(firstNonBlank(
                System.getProperty("apexpulse.requireAuth"),
                props.getProperty("market.requireAuth"),
                "true"
        ));
        String configuredInvite = firstNonBlank(
                System.getProperty("apexpulse.adminInviteCode"),
                System.getenv("ADMIN_INVITE_CODE"),
                props.getProperty("admin.inviteCode")
        );
        String adminInvite = configuredInvite != null ? configuredInvite.trim() : generateOneTimeInviteCode();

        return new AppConfig(dataDir, jdbcUrl, dbUser, dbPass, maxPool, resolvedPort,
                https, ksPath, ksPass, backupMins, aiLimit, auth, adminInvite);
    }

    private static String generateOneTimeInviteCode() {
        byte[] bytes = new byte[6];
        INVITE_RNG.nextBytes(bytes);
        return "ADM-" + HexFormat.of().withUpperCase().formatHex(bytes);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null) return v;
        }
        return "";
    }

    private static int parseIntOr(String raw, int def) {
        if (raw == null || raw.isBlank()) return def;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return def;
        }
    }
}

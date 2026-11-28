package com.apexpulse.market.security;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.exception.PersistenceException;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Cryptographic session token issuer and validator persisted in H2/Postgres `user_sessions`.
 * Enforces expiration and clean revocation on sign-out.
 */
public class SessionManager {
    private static final long SESSION_TTL_HOURS = 24;
    private static final SecureRandom RNG = new SecureRandom();
    private final DatabaseManager db;

    public SessionManager(DatabaseManager db) {
        this.db = db;
    }

    public String createSession(long userId) throws PersistenceException {
        byte[] raw = new byte[32];
        RNG.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String tokenHash = PasswordHasher.sha256Hex(token);
        Instant now = Instant.now();
        Instant expires = now.plusSeconds(SESSION_TTL_HOURS * 3600L);

        String sql = """
                INSERT INTO user_sessions (token_hash, user_id, expires_at, created_at)
                VALUES (?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            ps.setLong(2, userId);
            ps.setObject(3, DatabaseManager.toUtcOffset(expires));
            ps.setObject(4, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            return token;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to create authenticated session", ex);
        }
    }

    public Optional<Long> validateSession(String rawBearerToken) throws PersistenceException {
        if (rawBearerToken == null || rawBearerToken.isBlank()) {
            return Optional.empty();
        }
        String tokenHash = PasswordHasher.sha256Hex(rawBearerToken.trim());
        String sql = "SELECT user_id, expires_at FROM user_sessions WHERE token_hash = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Instant expiresAt = DatabaseManager.readInstant(rs, "expires_at");
                if (Instant.now().isAfter(expiresAt)) {
                    revokeSession(rawBearerToken);
                    return Optional.empty();
                }
                return Optional.of(rs.getLong("user_id"));
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to validate session token", ex);
        }
    }

    public void revokeSession(String rawBearerToken) {
        if (rawBearerToken == null || rawBearerToken.isBlank()) return;
        String tokenHash = PasswordHasher.sha256Hex(rawBearerToken.trim());
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM user_sessions WHERE token_hash = ?")) {
            ps.setString(1, tokenHash);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public int revokeAllForUser(long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM user_sessions WHERE user_id = ?")) {
            ps.setLong(1, userId);
            return ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed revoking active sessions for user #" + userId, ex);
        }
    }
}

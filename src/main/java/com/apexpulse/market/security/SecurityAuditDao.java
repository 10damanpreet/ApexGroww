package com.apexpulse.market.security;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.exception.PersistenceException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** JDBC repository recording authentication, order, withdrawal, and KYC security audit events. */
public class SecurityAuditDao {
    public record SecurityAuditEntry(
            long id,
            Long userId,
            String eventType,
            String details,
            Instant createdAt
    ) {
    }

    private final DatabaseManager db;

    public SecurityAuditDao(DatabaseManager db) {
        this.db = db;
    }

    public void log(Long userId, String eventType, String details) {
        String sql = """
                INSERT INTO security_audit_log (user_id, event_type, details, created_at)
                VALUES (?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (userId != null) {
                ps.setLong(1, userId);
            } else {
                ps.setNull(1, java.sql.Types.BIGINT);
            }
            ps.setString(2, eventType != null ? eventType : "EVENT");
            String safeDetails = details != null ? details : "";
            if (safeDetails.length() > 480) safeDetails = safeDetails.substring(0, 480);
            ps.setString(3, safeDetails);
            ps.setObject(4, DatabaseManager.toUtcOffset(Instant.now()));
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public List<SecurityAuditEntry> findByUser(long userId, int limit) throws PersistenceException {
        String sql = """
                SELECT id, user_id, event_type, details, created_at
                FROM security_audit_log
                WHERE user_id = ?
                ORDER BY id DESC
                LIMIT ?
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, Math.max(1, Math.min(limit, 200)));
            try (ResultSet rs = ps.executeQuery()) {
                List<SecurityAuditEntry> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new SecurityAuditEntry(
                            rs.getLong("id"),
                            rs.getObject("user_id", Long.class),
                            rs.getString("event_type"),
                            rs.getString("details"),
                            DatabaseManager.readInstant(rs, "created_at")
                    ));
                }
                return rows;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch security audit log", ex);
        }
    }

    public List<SecurityAuditEntry> findAllRecent(int limit) throws PersistenceException {
        String sql = """
                SELECT id, user_id, event_type, details, created_at
                FROM security_audit_log
                ORDER BY id DESC
                LIMIT ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, Math.min(limit, 300)));
            try (ResultSet rs = ps.executeQuery()) {
                List<SecurityAuditEntry> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new SecurityAuditEntry(
                            rs.getLong("id"),
                            rs.getObject("user_id", Long.class),
                            rs.getString("event_type"),
                            rs.getString("details"),
                            DatabaseManager.readInstant(rs, "created_at")
                    ));
                }
                return rows;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed fetching global security audit log", ex);
        }
    }
}

package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.PriceAlert;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** JDBC repository for real-time ABOVE / BELOW / PCT_CHANGE price alert rules. */
public class PriceAlertDao {
    private final DatabaseManager db;

    public PriceAlertDao(DatabaseManager db) {
        this.db = db;
    }

    public PriceAlert create(long userId, String symbol, String conditionType, BigDecimal targetValue)
            throws PersistenceException {
        Instant now = Instant.now();
        String sql = """
                INSERT INTO price_alerts (user_id, symbol, condition_type, target_value, status, created_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol.trim().toUpperCase());
            ps.setString(3, conditionType.trim().toUpperCase());
            ps.setBigDecimal(4, targetValue);
            ps.setObject(5, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new PriceAlert(id, userId, symbol.trim().toUpperCase(),
                        conditionType.trim().toUpperCase(), targetValue, "ACTIVE", null, now, null);
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed creating price alert", ex);
        }
    }

    public List<PriceAlert> findByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT id, user_id, symbol, condition_type, target_value, status, triggered_price, created_at, triggered_at
                FROM price_alerts WHERE user_id = ? ORDER BY id DESC
                """;
        return queryAlerts(sql, userId);
    }

    public List<PriceAlert> findAllActive() throws PersistenceException {
        String sql = """
                SELECT id, user_id, symbol, condition_type, target_value, status, triggered_price, created_at, triggered_at
                FROM price_alerts WHERE status = 'ACTIVE' ORDER BY id ASC
                """;
        return queryAlerts(sql, null);
    }

    public boolean markTriggered(long id, BigDecimal triggeredPrice, Instant triggeredAt) {
        String sql = """
                UPDATE price_alerts
                SET status = 'TRIGGERED', triggered_price = ?, triggered_at = ?
                WHERE id = ? AND status = 'ACTIVE'
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBigDecimal(1, triggeredPrice);
            ps.setObject(2, DatabaseManager.toUtcOffset(triggeredAt));
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException ignored) {
            return false;
        }
    }

    public void delete(long id, long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM price_alerts WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, id);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed deleting price alert", ex);
        }
    }

    private List<PriceAlert> queryAlerts(String sql, Long userId) throws PersistenceException {
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            if (userId != null) ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<PriceAlert> list = new ArrayList<>();
                while (rs.next()) {
                    Instant trigAt = rs.getObject("triggered_at") != null
                            ? DatabaseManager.readInstant(rs, "triggered_at")
                            : null;
                    list.add(new PriceAlert(
                            rs.getLong("id"),
                            rs.getLong("user_id"),
                            rs.getString("symbol"),
                            rs.getString("condition_type"),
                            rs.getBigDecimal("target_value"),
                            rs.getString("status"),
                            rs.getBigDecimal("triggered_price"),
                            DatabaseManager.readInstant(rs, "created_at"),
                            trigAt
                    ));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading price alerts", ex);
        }
    }
}

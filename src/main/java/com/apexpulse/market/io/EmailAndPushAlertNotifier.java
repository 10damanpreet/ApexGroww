package com.apexpulse.market.io;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.model.AlertNotification;
import com.apexpulse.market.model.PriceAlert;
import com.apexpulse.market.model.UserAccount;
import com.apexpulse.market.security.PanProtector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Offline price-alert dispatcher recording Email & PWA Web Push notifications into persistent outbox
 * storage whenever price thresholds trigger while browser tabs are closed or disconnected.
 */
public class EmailAndPushAlertNotifier implements AlertNotifier {
    private static final Logger LOG = LoggerFactory.getLogger(EmailAndPushAlertNotifier.class);
    private final DatabaseManager db;

    public EmailAndPushAlertNotifier(DatabaseManager db) {
        this.db = db;
    }

    @Override
    public void dispatchOfflineAlert(UserAccount user, PriceAlert alert) {
        if (user == null || alert == null) {
            return;
        }
        Instant now = alert.triggeredAt() != null ? alert.triggeredAt() : Instant.now();
        String subject = String.format("ApexGroww Price Alert: %s %s %s",
                alert.symbol(), alert.conditionType(), alert.targetValue().toPlainString());
        String body = String.format("%s reached INR %s (target %s %s) at %s",
                alert.symbol(),
                alert.triggeredPrice() != null ? alert.triggeredPrice().toPlainString() : alert.targetValue().toPlainString(),
                alert.conditionType(),
                alert.targetValue().toPlainString(),
                now.toString());

        String emailRecipient = (user.getEmail() != null && !user.getEmail().isBlank())
                ? user.getEmail()
                : (!user.getPhone().isBlank() ? PanProtector.maskPhone(user.getPhone()) + " (SMS/Email)" : user.getUsername() + "@demat.local");

        insertNotification(user.getId(), "EMAIL", emailRecipient, alert.symbol(), subject, body, "SENT_SANDBOX", now);

        List<String> pushEndpoints = findPushEndpoints(user.getId());
        if (pushEndpoints.isEmpty()) {
            insertNotification(user.getId(), "WEB_PUSH", "PWA-Subscriber:" + user.getUsername(),
                    alert.symbol(), subject, body, "QUEUED_PUSH", now);
        } else {
            for (String ep : pushEndpoints) {
                insertNotification(user.getId(), "WEB_PUSH", ep, alert.symbol(), subject, body, "PUSH_DISPATCHED", now);
            }
        }
    }

    private void insertNotification(long userId, String channel, String recipient, String symbol,
                                    String subject, String message, String status, Instant now) {
        String sql = """
                INSERT INTO alert_notifications (user_id, channel, recipient, symbol, subject, message, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, channel);
            ps.setString(3, recipient);
            ps.setString(4, symbol);
            ps.setString(5, subject);
            ps.setString(6, message);
            ps.setString(7, status);
            ps.setObject(8, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
        } catch (SQLException ex) {
            LOG.debug("Offline alert insert skipped: {}", ex.getMessage());
        }
    }

    @Override
    public void registerPushSubscription(long userId, String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return;
        }
        String sql = db.isPostgres()
                ? """
                INSERT INTO push_subscriptions (user_id, endpoint, created_at) VALUES (?, ?, ?)
                ON CONFLICT (user_id, endpoint) DO NOTHING
                """
                : """
                MERGE INTO push_subscriptions (user_id, endpoint, created_at)
                KEY (user_id, endpoint) VALUES (?, ?, ?)
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, endpoint.trim());
            ps.setObject(3, DatabaseManager.toUtcOffset(Instant.now()));
            ps.executeUpdate();
        } catch (SQLException ex) {
            LOG.debug("Push subscription save failed: {}", ex.getMessage());
        }
    }

    private List<String> findPushEndpoints(long userId) {
        List<String> res = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT endpoint FROM push_subscriptions WHERE user_id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    res.add(rs.getString(1));
                }
            }
        } catch (SQLException ignored) {
        }
        return res;
    }

    @Override
    public List<AlertNotification> getNotificationsForUser(long userId, int limit) {
        String sql = """
                SELECT id, user_id, channel, recipient, symbol, subject, message, status, created_at
                FROM alert_notifications WHERE user_id = ? ORDER BY id DESC LIMIT ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, Math.max(1, Math.min(limit, 200)));
            return readRows(ps);
        } catch (SQLException ex) {
            return List.of();
        }
    }

    @Override
    public List<AlertNotification> getAllNotifications(int limit) {
        String sql = """
                SELECT id, user_id, channel, recipient, symbol, subject, message, status, created_at
                FROM alert_notifications ORDER BY id DESC LIMIT ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, Math.min(limit, 200)));
            return readRows(ps);
        } catch (SQLException ex) {
            return List.of();
        }
    }

    private static List<AlertNotification> readRows(PreparedStatement ps) throws SQLException {
        List<AlertNotification> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new AlertNotification(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getString("channel"),
                        rs.getString("recipient"),
                        rs.getString("symbol"),
                        rs.getString("subject"),
                        rs.getString("message"),
                        rs.getString("status"),
                        DatabaseManager.readInstant(rs, "created_at")
                ));
            }
        }
        return out;
    }
}

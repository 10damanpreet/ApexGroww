package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.SipPlan;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JDBC repository managing Mutual Fund holdings and Systematic Investment Plans (SIPs). */
public class MutualFundDao {
    public record MfHoldingRow(
            long userId,
            String schemeCode,
            String schemeName,
            String category,
            BigDecimal units,
            BigDecimal avgNav,
            BigDecimal investedAmount,
            Instant updatedAt
    ) {
    }

    private final DatabaseManager db;

    public MutualFundDao(DatabaseManager db) {
        this.db = db;
    }

    public List<MfHoldingRow> findHoldingsByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT user_id, scheme_code, scheme_name, category, units, avg_nav, invested_amount, updated_at
                FROM mf_holdings
                WHERE user_id = ?
                ORDER BY invested_amount DESC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<MfHoldingRow> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(mapHolding(rs));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to load mutual fund holdings", ex);
        }
    }

    public Optional<MfHoldingRow> findHolding(Connection conn, long userId, String schemeCode) throws SQLException {
        String sql = """
                SELECT user_id, scheme_code, scheme_name, category, units, avg_nav, invested_amount, updated_at
                FROM mf_holdings
                WHERE user_id = ? AND scheme_code = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapHolding(rs)) : Optional.empty();
            }
        }
    }

    public void upsertHolding(
            Connection conn,
            long userId,
            String schemeCode,
            String schemeName,
            String category,
            BigDecimal units,
            BigDecimal avgNav,
            BigDecimal investedAmount,
            Instant updatedAt
    ) throws SQLException {
        String sql = db.isPostgres()
                ? """
                INSERT INTO mf_holdings (user_id, scheme_code, scheme_name, category, units, avg_nav, invested_amount, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, scheme_code) DO UPDATE SET
                    scheme_name = EXCLUDED.scheme_name,
                    category = EXCLUDED.category,
                    units = EXCLUDED.units,
                    avg_nav = EXCLUDED.avg_nav,
                    invested_amount = EXCLUDED.invested_amount,
                    updated_at = EXCLUDED.updated_at
                """
                : """
                MERGE INTO mf_holdings (user_id, scheme_code, scheme_name, category, units, avg_nav, invested_amount, updated_at)
                KEY (user_id, scheme_code) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            ps.setString(3, schemeName);
            ps.setString(4, category);
            ps.setBigDecimal(5, units);
            ps.setBigDecimal(6, avgNav);
            ps.setBigDecimal(7, investedAmount);
            ps.setObject(8, DatabaseManager.toUtcOffset(updatedAt));
            ps.executeUpdate();
        }
    }

    public void deleteHolding(Connection conn, long userId, String schemeCode) throws SQLException {
        String sql = "DELETE FROM mf_holdings WHERE user_id = ? AND scheme_code = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            ps.executeUpdate();
        }
    }

    public SipPlan insertSip(
            Connection conn,
            long userId,
            String schemeCode,
            String schemeName,
            BigDecimal monthlyAmount,
            int sipDay,
            int installmentsPaid,
            String status,
            String nextRunDate,
            Instant createdAt
    ) throws SQLException {
        String sql = """
                INSERT INTO sip_plans (user_id, scheme_code, scheme_name, monthly_amount, sip_day, installments_paid, status, next_run_date, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            ps.setString(3, schemeName);
            ps.setBigDecimal(4, monthlyAmount);
            ps.setInt(5, sipDay);
            ps.setInt(6, installmentsPaid);
            ps.setString(7, status);
            ps.setString(8, nextRunDate);
            ps.setObject(9, DatabaseManager.toUtcOffset(createdAt));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new SipPlan(id, userId, schemeCode, schemeName, monthlyAmount, sipDay,
                        installmentsPaid, status, nextRunDate, createdAt);
            }
        }
    }

    public List<SipPlan> findSipsByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT id, user_id, scheme_code, scheme_name, monthly_amount, sip_day, installments_paid, status, next_run_date, created_at
                FROM sip_plans
                WHERE user_id = ?
                ORDER BY id DESC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<SipPlan> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(mapSip(rs));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch SIP plans", ex);
        }
    }

    public Optional<SipPlan> findSipById(Connection conn, long sipId) throws SQLException {
        String sql = """
                SELECT id, user_id, scheme_code, scheme_name, monthly_amount, sip_day, installments_paid, status, next_run_date, created_at
                FROM sip_plans WHERE id = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, sipId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapSip(rs)) : Optional.empty();
            }
        }
    }

    public List<SipPlan> findAllActiveSips() throws PersistenceException {
        String sql = """
                SELECT id, user_id, scheme_code, scheme_name, monthly_amount, sip_day, installments_paid, status, next_run_date, created_at
                FROM sip_plans WHERE status = 'ACTIVE' ORDER BY next_run_date ASC, id ASC
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<SipPlan> list = new ArrayList<>();
            while (rs.next()) {
                list.add(mapSip(rs));
            }
            return list;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading active SIP plans", ex);
        }
    }

    public void updateSipInstallment(Connection conn, long sipId, int newCount, String nextRunDate) throws SQLException {
        String sql = "UPDATE sip_plans SET installments_paid = ?, next_run_date = ? WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, newCount);
            ps.setString(2, nextRunDate);
            ps.setLong(3, sipId);
            ps.executeUpdate();
        }
    }

    public void updateSipStatus(long sipId, long userId, String status) throws PersistenceException {
        String sql = "UPDATE sip_plans SET status = ? WHERE id = ? AND user_id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setLong(2, sipId);
            ps.setLong(3, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to update SIP status", ex);
        }
    }

    private static MfHoldingRow mapHolding(ResultSet rs) throws SQLException {
        return new MfHoldingRow(
                rs.getLong("user_id"),
                rs.getString("scheme_code"),
                rs.getString("scheme_name"),
                rs.getString("category"),
                rs.getBigDecimal("units"),
                rs.getBigDecimal("avg_nav"),
                rs.getBigDecimal("invested_amount"),
                DatabaseManager.readInstant(rs, "updated_at")
        );
    }

    private static SipPlan mapSip(ResultSet rs) throws SQLException {
        return new SipPlan(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("scheme_code"),
                rs.getString("scheme_name"),
                rs.getBigDecimal("monthly_amount"),
                rs.getInt("sip_day"),
                rs.getInt("installments_paid"),
                rs.getString("status"),
                rs.getString("next_run_date"),
                DatabaseManager.readInstant(rs, "created_at")
        );
    }
}

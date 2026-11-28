package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.CorporateAction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JDBC repository for corporate actions calendar (Dividends, Stock Splits, Bonus issues). */
public class CorporateActionDao {
    private final DatabaseManager db;

    public CorporateActionDao(DatabaseManager db) {
        this.db = db;
    }

    public void seedDefaultActionsIfEmpty() throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement cnt = conn.prepareStatement("SELECT COUNT(*) FROM corporate_actions");
             ResultSet rs = cnt.executeQuery()) {
            if (rs.next() && rs.getLong(1) > 0) {
                return;
            }
            List<CorporateAction> seeds = List.of(
                    new CorporateAction(0, "TCS.NS", "DIVIDEND", new BigDecimal("28.00"), "2026-12-10",
                            "Q3 Interim Dividend of Rs 28.00 per share declared by TCS Board", false),
                    new CorporateAction(0, "INFY.NS", "DIVIDEND", new BigDecimal("21.00"), "2026-12-15",
                            "Interim Dividend of Rs 21.00 per share (Infosys Ltd.)", false),
                    new CorporateAction(0, "RELIANCE.NS", "BONUS", new BigDecimal("1.00"), "2026-12-22",
                            "1:1 Bonus Equity Share Issue (1 extra share per 1 share held)", false),
                    new CorporateAction(0, "HDFCBANK.NS", "SPLIT", new BigDecimal("2.00"), "2026-12-28",
                            "1:2 Stock Split (face value split doubling share count & halving cost)", false),
                    new CorporateAction(0, "ITC.NS", "DIVIDEND", new BigDecimal("7.50"), "2027-01-08",
                            "Final Dividend of Rs 7.50 per equity share", false)
            );
            String sql = """
                    INSERT INTO corporate_actions (symbol, action_type, ratio_or_amount, ex_date, description, applied)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (CorporateAction ca : seeds) {
                    ps.setString(1, ca.symbol());
                    ps.setString(2, ca.actionType());
                    ps.setBigDecimal(3, ca.ratioOrAmount());
                    ps.setString(4, ca.exDate());
                    ps.setString(5, ca.description());
                    ps.setBoolean(6, false);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed seeding corporate actions calendar", ex);
        }
    }

    public List<CorporateAction> findAll() throws PersistenceException {
        String sql = "SELECT id, symbol, action_type, ratio_or_amount, ex_date, description, applied FROM corporate_actions ORDER BY id ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<CorporateAction> list = new ArrayList<>();
            while (rs.next()) {
                list.add(mapRow(rs));
            }
            return list;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading corporate actions", ex);
        }
    }

    public Optional<CorporateAction> findById(long id) throws PersistenceException {
        String sql = "SELECT id, symbol, action_type, ratio_or_amount, ex_date, description, applied FROM corporate_actions WHERE id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed fetching corporate action", ex);
        }
    }

    public CorporateAction insert(String symbol, String actionType, BigDecimal ratioOrAmount,
                                  String exDate, String description) throws PersistenceException {
        String sql = """
                INSERT INTO corporate_actions (symbol, action_type, ratio_or_amount, ex_date, description, applied)
                VALUES (?, ?, ?, ?, ?, FALSE)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, symbol.trim().toUpperCase());
            ps.setString(2, actionType.trim().toUpperCase());
            ps.setBigDecimal(3, ratioOrAmount);
            ps.setString(4, exDate);
            ps.setString(5, description);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new CorporateAction(id, symbol.trim().toUpperCase(), actionType.trim().toUpperCase(),
                        ratioOrAmount, exDate, description, false);
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed creating corporate action", ex);
        }
    }

    public void markApplied(Connection conn, long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE corporate_actions SET applied = TRUE WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    public List<CorporateAction> findDuePendingByExDate(String isoDate) throws PersistenceException {
        String sql = """
                SELECT id, symbol, action_type, ratio_or_amount, ex_date, description, applied
                FROM corporate_actions
                WHERE applied = FALSE AND ex_date <= ?
                ORDER BY ex_date ASC, id ASC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, isoDate);
            try (ResultSet rs = ps.executeQuery()) {
                List<CorporateAction> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed querying due corporate actions", ex);
        }
    }

    private static CorporateAction mapRow(ResultSet rs) throws SQLException {
        return new CorporateAction(
                rs.getLong("id"),
                rs.getString("symbol"),
                rs.getString("action_type"),
                rs.getBigDecimal("ratio_or_amount"),
                rs.getString("ex_date"),
                rs.getString("description"),
                rs.getBoolean("applied")
        );
    }
}

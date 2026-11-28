package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.FinancialGoal;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** JDBC repository for Track-Real-Portfolio external broker holdings and goal-based SIP planners. */
public class ExternalAndGoalDao {
    public record ExternalRow(
            long id,
            long userId,
            String symbol,
            String brokerName,
            int quantity,
            BigDecimal avgBuyPrice,
            String buyDate,
            Instant createdAt
    ) {
    }

    private final DatabaseManager db;

    public ExternalAndGoalDao(DatabaseManager db) {
        this.db = db;
    }

    public ExternalRow addExternalHolding(long userId, String symbol, String brokerName,
                                          int quantity, BigDecimal avgBuyPrice, String buyDate)
            throws PersistenceException {
        Instant now = Instant.now();
        String sql = """
                INSERT INTO external_holdings (user_id, symbol, broker_name, quantity, avg_buy_price, buy_date, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol.trim().toUpperCase());
            ps.setString(3, brokerName.trim());
            ps.setInt(4, quantity);
            ps.setBigDecimal(5, avgBuyPrice);
            ps.setString(6, buyDate);
            ps.setObject(7, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new ExternalRow(id, userId, symbol.trim().toUpperCase(), brokerName.trim(),
                        quantity, avgBuyPrice, buyDate, now);
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed saving external broker holding", ex);
        }
    }

    public List<ExternalRow> findExternalByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT id, user_id, symbol, broker_name, quantity, avg_buy_price, buy_date, created_at
                FROM external_holdings WHERE user_id = ? ORDER BY id DESC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<ExternalRow> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(new ExternalRow(
                            rs.getLong("id"),
                            rs.getLong("user_id"),
                            rs.getString("symbol"),
                            rs.getString("broker_name"),
                            rs.getInt("quantity"),
                            rs.getBigDecimal("avg_buy_price"),
                            rs.getString("buy_date"),
                            DatabaseManager.readInstant(rs, "created_at")
                    ));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading external portfolio", ex);
        }
    }

    public void deleteExternal(long id, long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM external_holdings WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, id);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed deleting external holding", ex);
        }
    }

    public FinancialGoal createGoal(long userId, String goalName, String category, BigDecimal targetAmount,
                                    int targetYears, double expectedReturnPct, BigDecimal monthlySip,
                                    BigDecimal currentSaved) throws PersistenceException {
        Instant now = Instant.now();
        String sql = """
                INSERT INTO financial_goals (user_id, goal_name, category, target_amount, target_years, expected_return_pct, monthly_sip, current_saved, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, goalName.trim());
            ps.setString(3, category.trim());
            ps.setBigDecimal(4, targetAmount);
            ps.setInt(5, targetYears);
            ps.setDouble(6, expectedReturnPct);
            ps.setBigDecimal(7, monthlySip);
            ps.setBigDecimal(8, currentSaved);
            ps.setObject(9, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new FinancialGoal(id, userId, goalName.trim(), category.trim(), targetAmount,
                        targetYears, expectedReturnPct, monthlySip, currentSaved, now);
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed saving financial goal", ex);
        }
    }

    public List<FinancialGoal> findGoalsByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT id, user_id, goal_name, category, target_amount, target_years, expected_return_pct, monthly_sip, current_saved, created_at
                FROM financial_goals WHERE user_id = ? ORDER BY id DESC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<FinancialGoal> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(new FinancialGoal(
                            rs.getLong("id"),
                            rs.getLong("user_id"),
                            rs.getString("goal_name"),
                            rs.getString("category"),
                            rs.getBigDecimal("target_amount"),
                            rs.getInt("target_years"),
                            rs.getDouble("expected_return_pct"),
                            rs.getBigDecimal("monthly_sip"),
                            rs.getBigDecimal("current_saved"),
                            DatabaseManager.readInstant(rs, "created_at")
                    ));
                }
                return list;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading financial goals", ex);
        }
    }

    public void deleteGoal(long id, long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM financial_goals WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, id);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed deleting goal", ex);
        }
    }
}

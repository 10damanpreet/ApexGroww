package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JDBC repository maintaining normalized trader share holdings and blocked shares for pending SELLs. */
public class PortfolioDao {
    private final DatabaseManager db;

    public record HoldingRow(
            long userId,
            String symbol,
            int quantity,
            int reservedQuantity,
            BigDecimal avgCostBasis,
            Instant updatedAt
    ) {
        public HoldingRow(long userId, String symbol, int quantity, BigDecimal avgCostBasis, Instant updatedAt) {
            this(userId, symbol, quantity, 0, avgCostBasis, updatedAt);
        }

        public int availableQuantity() {
            return Math.max(0, quantity - reservedQuantity);
        }
    }

    public PortfolioDao(DatabaseManager db) {
        this.db = db;
    }

    public List<HoldingRow> findByUser(long userId) throws PersistenceException {
        try (Connection conn = db.getConnection()) {
            return findByUser(conn, userId);
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to query portfolio holdings for user " + userId, ex);
        }
    }

    public List<HoldingRow> findByUser(Connection conn, long userId) throws SQLException {
        String sql = """
                SELECT user_id, symbol, quantity, reserved_quantity, avg_cost_basis, updated_at
                FROM portfolio_holdings
                WHERE user_id = ?
                ORDER BY symbol ASC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<HoldingRow> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(mapRow(rs));
                }
                return rows;
            }
        }
    }

    public Optional<HoldingRow> findHolding(Connection conn, long userId, String symbol) throws SQLException {
        String sql = """
                SELECT user_id, symbol, quantity, reserved_quantity, avg_cost_basis, updated_at
                FROM portfolio_holdings
                WHERE user_id = ? AND symbol = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public void upsertHolding(Connection conn, long userId, String symbol, int quantity,
                              BigDecimal avgCostBasis, Instant updatedAt) throws SQLException {
        int currentReserved = findHolding(conn, userId, symbol)
                .map(HoldingRow::reservedQuantity)
                .orElse(0);
        upsertHolding(conn, userId, symbol, quantity, Math.min(currentReserved, quantity), avgCostBasis, updatedAt);
    }

    public void upsertHolding(Connection conn, long userId, String symbol, int quantity, int reservedQuantity,
                              BigDecimal avgCostBasis, Instant updatedAt) throws SQLException {
        String sql = db.isPostgres()
                ? """
                INSERT INTO portfolio_holdings (user_id, symbol, quantity, reserved_quantity, avg_cost_basis, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, symbol) DO UPDATE SET
                    quantity = EXCLUDED.quantity,
                    reserved_quantity = EXCLUDED.reserved_quantity,
                    avg_cost_basis = EXCLUDED.avg_cost_basis,
                    updated_at = EXCLUDED.updated_at
                """
                : """
                MERGE INTO portfolio_holdings (user_id, symbol, quantity, reserved_quantity, avg_cost_basis, updated_at)
                KEY (user_id, symbol) VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol);
            ps.setInt(3, quantity);
            ps.setInt(4, Math.max(0, reservedQuantity));
            ps.setBigDecimal(5, avgCostBasis);
            ps.setObject(6, DatabaseManager.toUtcOffset(updatedAt));
            ps.executeUpdate();
        }
    }

    public void updateReservedQuantity(Connection conn, long userId, String symbol, int reservedQuantity) throws SQLException {
        String sql = "UPDATE portfolio_holdings SET reserved_quantity = ? WHERE user_id = ? AND symbol = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, reservedQuantity));
            ps.setLong(2, userId);
            ps.setString(3, symbol);
            ps.executeUpdate();
        }
    }

    public void deleteHolding(Connection conn, long userId, String symbol) throws SQLException {
        String sql = "DELETE FROM portfolio_holdings WHERE user_id = ? AND symbol = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol);
            ps.executeUpdate();
        }
    }

    private static HoldingRow mapRow(ResultSet rs) throws SQLException {
        return new HoldingRow(
                rs.getLong("user_id"),
                rs.getString("symbol"),
                rs.getInt("quantity"),
                rs.getInt("reserved_quantity"),
                rs.getBigDecimal("avg_cost_basis"),
                DatabaseManager.readInstant(rs, "updated_at")
        );
    }
}

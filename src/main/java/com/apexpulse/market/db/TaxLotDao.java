package com.apexpulse.market.db;

import com.apexpulse.market.model.TaxLot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** JDBC repository maintaining FIFO tax lots (STCG/LTCG basis) and corporate action adjustments. */
public class TaxLotDao {
    private final DatabaseManager db;

    public TaxLotDao(DatabaseManager db) {
        this.db = db;
    }

    public TaxLot insertLot(Connection conn, long userId, String symbol, int qty,
                            BigDecimal unitCostWithCharges, Instant acquiredAt) throws SQLException {
        String sql = """
                INSERT INTO tax_lots (user_id, symbol, original_qty, remaining_qty, unit_cost_with_charges, acquired_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol);
            ps.setInt(3, qty);
            ps.setInt(4, qty);
            ps.setBigDecimal(5, unitCostWithCharges.setScale(4, RoundingMode.HALF_UP));
            ps.setObject(6, DatabaseManager.toUtcOffset(acquiredAt));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new TaxLot(id, userId, symbol, qty, qty, unitCostWithCharges, acquiredAt);
            }
        }
    }

    public List<TaxLot> findOpenLotsFifo(Connection conn, long userId, String symbol) throws SQLException {
        String sql = """
                SELECT id, user_id, symbol, original_qty, remaining_qty, unit_cost_with_charges, acquired_at
                FROM tax_lots
                WHERE user_id = ? AND symbol = ? AND remaining_qty > 0
                ORDER BY acquired_at ASC, id ASC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                List<TaxLot> lots = new ArrayList<>();
                while (rs.next()) {
                    lots.add(new TaxLot(
                            rs.getLong("id"),
                            rs.getLong("user_id"),
                            rs.getString("symbol"),
                            rs.getInt("original_qty"),
                            rs.getInt("remaining_qty"),
                            rs.getBigDecimal("unit_cost_with_charges"),
                            DatabaseManager.readInstant(rs, "acquired_at")
                    ));
                }
                return lots;
            }
        }
    }

    public void updateRemainingQty(Connection conn, long lotId, int remainingQty) throws SQLException {
        String sql = "UPDATE tax_lots SET remaining_qty = ? WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, remainingQty));
            ps.setLong(2, lotId);
            ps.executeUpdate();
        }
    }

    public void adjustLotsForSplitOrBonus(Connection conn, long userId, String symbol,
                                          int multiplierNum, int multiplierDen) throws SQLException {
        if (multiplierNum <= 0 || multiplierDen <= 0) return;
        List<TaxLot> lots = findOpenLotsFifo(conn, userId, symbol);
        String sql = "UPDATE tax_lots SET original_qty = ?, remaining_qty = ?, unit_cost_with_charges = ? WHERE id = ?";
        for (TaxLot lot : lots) {
            int nextOrig = (lot.originalQty() * multiplierNum) / multiplierDen;
            int nextRem = (lot.remainingQty() * multiplierNum) / multiplierDen;
            BigDecimal nextCost = lot.unitCostWithCharges()
                    .multiply(BigDecimal.valueOf(multiplierDen))
                    .divide(BigDecimal.valueOf(multiplierNum), 4, RoundingMode.HALF_UP);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, Math.max(1, nextOrig));
                ps.setInt(2, Math.max(1, nextRem));
                ps.setBigDecimal(3, nextCost);
                ps.setLong(4, lot.id());
                ps.executeUpdate();
            }
        }
    }
}

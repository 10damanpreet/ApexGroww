package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.OrderType;
import com.apexpulse.market.model.OrderValidity;
import com.apexpulse.market.model.ProductType;
import com.apexpulse.market.model.TransactionRecord;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JDBC repository for equity trade execution history, CNC/MIS products, validity (DAY/GTC),
 * statutory charge columns, reserved margin tracking, unbounded FIFO streaming, and pending order lifecycle.
 */
public class TransactionDao {
    private static final String SELECT_COLS = """
            SELECT t.id, t.user_id, u.username, t.symbol, t.side, t.order_type, t.product_type, t.validity,
                   t.quantity, t.limit_price, t.executed_price, t.total_amount, t.realized_pnl,
                   t.brokerage, t.stt, t.gst, t.other_charges, t.net_amount, t.reserved_amount,
                   t.status, t.thread_name, t.note, t.created_at
            FROM transactions t
            JOIN users u ON u.id = t.user_id
            """;

    private final DatabaseManager db;

    public TransactionDao(DatabaseManager db) {
        this.db = db;
    }

    public TransactionRecord insert(Connection conn, TransactionRecord tx) throws SQLException {
        String sql = """
                INSERT INTO transactions (
                    user_id, symbol, side, order_type, product_type, validity, quantity, limit_price, executed_price,
                    total_amount, realized_pnl, brokerage, stt, gst, other_charges, net_amount, reserved_amount,
                    status, thread_name, note, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        ChargesBreakdown ch = tx.charges() != null ? tx.charges() : ChargesBreakdown.zero(tx.totalAmount());
        ProductType prod = tx.productType() != null ? tx.productType() : ProductType.CNC;
        OrderValidity val = tx.validity() != null ? tx.validity() : OrderValidity.DAY;
        BigDecimal netAmt = tx.netAmount() != null ? tx.netAmount() : tx.totalAmount();
        BigDecimal resAmt = tx.reservedAmount() != null ? tx.reservedAmount() : BigDecimal.ZERO;

        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, tx.userId());
            ps.setString(2, tx.symbol());
            ps.setString(3, tx.side().name());
            ps.setString(4, tx.orderType().name());
            ps.setString(5, prod.name());
            ps.setString(6, val.name());
            ps.setInt(7, tx.quantity());
            if (tx.limitPrice() != null) {
                ps.setBigDecimal(8, tx.limitPrice());
            } else {
                ps.setNull(8, Types.DECIMAL);
            }
            if (tx.executedPrice() != null) {
                ps.setBigDecimal(9, tx.executedPrice());
            } else {
                ps.setNull(9, Types.DECIMAL);
            }
            ps.setBigDecimal(10, tx.totalAmount());
            ps.setBigDecimal(11, tx.realizedPnl());
            ps.setBigDecimal(12, ch.brokerage());
            ps.setBigDecimal(13, ch.stt());
            ps.setBigDecimal(14, ch.gst());
            ps.setBigDecimal(15, ch.exchangeTxnFee().add(ch.sebiFee()).add(ch.stampDuty()).add(ch.dpCharge()));
            ps.setBigDecimal(16, netAmt);
            ps.setBigDecimal(17, resAmt);
            ps.setString(18, tx.status().name());
            ps.setString(19, tx.threadName());
            ps.setString(20, tx.note());
            ps.setObject(21, DatabaseManager.toUtcOffset(tx.timestamp()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new TransactionRecord(
                        id, tx.userId(), tx.username(), tx.symbol(), tx.side(), tx.orderType(),
                        prod, val, tx.quantity(), tx.limitPrice(), tx.executedPrice(), tx.totalAmount(),
                        tx.realizedPnl(), ch, netAmt, resAmt, tx.status(), tx.threadName(), tx.note(), tx.timestamp()
                );
            }
        }
    }

    public Optional<TransactionRecord> findById(Connection conn, long orderId) throws SQLException {
        String sql = SELECT_COLS + " WHERE t.id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public List<TransactionRecord> findByUser(long userId, String symbolFilter, String statusFilter, int limit)
            throws PersistenceException {
        StringBuilder sql = new StringBuilder(SELECT_COLS + " WHERE t.user_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(userId);

        if (symbolFilter != null && !symbolFilter.isBlank() && !"ALL".equalsIgnoreCase(symbolFilter)) {
            sql.append(" AND t.symbol = ?");
            params.add(symbolFilter.trim().toUpperCase());
        }
        if (statusFilter != null && !statusFilter.isBlank() && !"ALL".equalsIgnoreCase(statusFilter)) {
            sql.append(" AND t.status = ?");
            params.add(statusFilter.trim().toUpperCase());
        }
        sql.append(" ORDER BY t.id DESC LIMIT ?");
        params.add(Math.max(1, Math.min(limit, 10_000)));

        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<TransactionRecord> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapRow(rs));
                }
                return result;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch transaction history", ex);
        }
    }

    /** Unbounded chronological fetch (no artificial LIMIT cap) so FIFO Tax P&L never truncates active accounts. */
    public List<TransactionRecord> findAllByUserChronological(long userId) throws PersistenceException {
        String sql = SELECT_COLS + " WHERE t.user_id = ? AND t.status = 'FILLED' ORDER BY t.created_at ASC, t.id ASC";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<TransactionRecord> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapRow(rs));
                }
                return result;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading unbounded tax history", ex);
        }
    }

    public List<TransactionRecord> findPendingLimitOrders() throws PersistenceException {
        String sql = SELECT_COLS + " WHERE t.status = 'PENDING' ORDER BY t.id ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<TransactionRecord> pending = new ArrayList<>();
            while (rs.next()) {
                pending.add(mapRow(rs));
            }
            return pending;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to query pending limit orders", ex);
        }
    }

    public int updateOrderStatus(Connection conn, long orderId, OrderStatus expectedCurrentStatus,
                                 OrderStatus newStatus, BigDecimal executedPrice, BigDecimal totalAmount,
                                 BigDecimal realizedPnl, ChargesBreakdown charges, BigDecimal netAmount,
                                 String threadName, String note, Instant timestamp)
            throws SQLException {
        ChargesBreakdown ch = charges != null ? charges : ChargesBreakdown.zero(totalAmount);
        BigDecimal otherCh = ch.exchangeTxnFee().add(ch.sebiFee()).add(ch.stampDuty()).add(ch.dpCharge());
        String sql = """
                UPDATE transactions
                SET status = ?, executed_price = ?, total_amount = ?, realized_pnl = ?,
                    brokerage = ?, stt = ?, gst = ?, other_charges = ?, net_amount = ?,
                    reserved_amount = 0.00, thread_name = ?, note = ?, created_at = ?
                WHERE id = ? AND status = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newStatus.name());
            if (executedPrice != null) {
                ps.setBigDecimal(2, executedPrice);
            } else {
                ps.setNull(2, Types.DECIMAL);
            }
            ps.setBigDecimal(3, totalAmount);
            ps.setBigDecimal(4, realizedPnl);
            ps.setBigDecimal(5, ch.brokerage());
            ps.setBigDecimal(6, ch.stt());
            ps.setBigDecimal(7, ch.gst());
            ps.setBigDecimal(8, otherCh);
            ps.setBigDecimal(9, netAmount != null ? netAmount : totalAmount);
            ps.setString(10, threadName);
            ps.setString(11, note);
            ps.setObject(12, DatabaseManager.toUtcOffset(timestamp));
            ps.setLong(13, orderId);
            ps.setString(14, expectedCurrentStatus.name());
            return ps.executeUpdate();
        }
    }

    public int modifyPendingOrder(Connection conn, long orderId, long userId, int newQty,
                                  BigDecimal newLimitPrice, BigDecimal newReservedAmount, String note) throws SQLException {
        String sql = """
                UPDATE transactions
                SET quantity = ?, limit_price = ?, reserved_amount = ?, note = ?
                WHERE id = ? AND user_id = ? AND status = 'PENDING'
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, newQty);
            if (newLimitPrice != null) {
                ps.setBigDecimal(2, newLimitPrice);
            } else {
                ps.setNull(2, Types.DECIMAL);
            }
            ps.setBigDecimal(3, newReservedAmount != null ? newReservedAmount : BigDecimal.ZERO);
            ps.setString(4, note);
            ps.setLong(5, orderId);
            ps.setLong(6, userId);
            return ps.executeUpdate();
        }
    }

    public int modifyPendingOrder(Connection conn, long orderId, long userId, int newQty,
                                  BigDecimal newLimitPrice, String note) throws SQLException {
        return modifyPendingOrder(conn, orderId, userId, newQty, newLimitPrice, BigDecimal.ZERO, note);
    }

    public BigDecimal sumRealizedPnlByUser(long userId) throws PersistenceException {
        String sql = "SELECT COALESCE(SUM(realized_pnl), 0) FROM transactions WHERE user_id = ? AND status = 'FILLED'";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to compute realized P&L", ex);
        }
    }

    public BigDecimal sumChargesByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT COALESCE(SUM(brokerage + stt + gst + other_charges), 0)
                FROM transactions WHERE user_id = ? AND status = 'FILLED'
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to compute total statutory charges", ex);
        }
    }

    private static TransactionRecord mapRow(ResultSet rs) throws SQLException {
        BigDecimal brok = rs.getBigDecimal("brokerage");
        BigDecimal stt = rs.getBigDecimal("stt");
        BigDecimal gst = rs.getBigDecimal("gst");
        BigDecimal other = rs.getBigDecimal("other_charges");
        BigDecimal gross = rs.getBigDecimal("total_amount");
        BigDecimal net = rs.getBigDecimal("net_amount");
        BigDecimal reserved = rs.getBigDecimal("reserved_amount");
        BigDecimal totalCh = brok.add(stt).add(gst).add(other);
        ChargesBreakdown ch = new ChargesBreakdown(
                brok, stt, other, BigDecimal.ZERO, BigDecimal.ZERO, gst, BigDecimal.ZERO, totalCh, gross, net);

        return new TransactionRecord(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("username"),
                rs.getString("symbol"),
                OrderSide.valueOf(rs.getString("side")),
                OrderType.valueOf(rs.getString("order_type")),
                ProductType.valueOf(rs.getString("product_type")),
                OrderValidity.valueOf(rs.getString("validity")),
                rs.getInt("quantity"),
                rs.getBigDecimal("limit_price"),
                rs.getBigDecimal("executed_price"),
                gross,
                rs.getBigDecimal("realized_pnl"),
                ch,
                net,
                reserved != null ? reserved : BigDecimal.ZERO,
                OrderStatus.valueOf(rs.getString("status")),
                rs.getString("thread_name"),
                rs.getString("note"),
                DatabaseManager.readInstant(rs, "created_at")
        );
    }
}

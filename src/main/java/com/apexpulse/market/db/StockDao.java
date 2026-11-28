package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.StockSnapshot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** JDBC repository for stocks and OHLC price tick history. */
public class StockDao {
    private final DatabaseManager db;

    public record SymbolTick(String symbol, PriceTick tick) {
    }

    public StockDao(DatabaseManager db) {
        this.db = db;
    }

    public List<Stock> findAll() throws PersistenceException {
        String sql = """
                SELECT symbol, company_name, sector, currency, exchange, current_price, previous_close,
                       day_open, day_high, day_low, fifty_two_week_high, fifty_two_week_low,
                       volume, volatility, drift, market_cap_billions, updated_at
                FROM stocks
                ORDER BY symbol ASC
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<Stock> stocks = new ArrayList<>();
            while (rs.next()) {
                stocks.add(new Stock(
                        rs.getString("symbol"),
                        rs.getString("company_name"),
                        rs.getString("sector"),
                        rs.getString("currency"),
                        rs.getString("exchange"),
                        rs.getBigDecimal("current_price"),
                        rs.getBigDecimal("previous_close"),
                        rs.getBigDecimal("day_open"),
                        rs.getBigDecimal("day_high"),
                        rs.getBigDecimal("day_low"),
                        rs.getBigDecimal("fifty_two_week_high"),
                        rs.getBigDecimal("fifty_two_week_low"),
                        rs.getLong("volume"),
                        rs.getDouble("volatility"),
                        rs.getDouble("drift"),
                        rs.getDouble("market_cap_billions"),
                        DatabaseManager.readInstant(rs, "updated_at")
                ));
            }
            return stocks;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to load stocks from database", ex);
        }
    }

    public void upsertStock(StockSnapshot s) throws PersistenceException {
        upsertBatch(List.of(s));
    }

    public void upsertBatch(List<StockSnapshot> snapshots) throws PersistenceException {
        if (snapshots.isEmpty()) {
            return;
        }
        String sql = db.isPostgres()
                ? """
                INSERT INTO stocks (
                    symbol, company_name, sector, currency, exchange, current_price, previous_close,
                    day_open, day_high, day_low, fifty_two_week_high, fifty_two_week_low,
                    volume, volatility, drift, market_cap_billions, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol) DO UPDATE SET
                    company_name = EXCLUDED.company_name,
                    sector = EXCLUDED.sector,
                    currency = EXCLUDED.currency,
                    exchange = EXCLUDED.exchange,
                    current_price = EXCLUDED.current_price,
                    previous_close = EXCLUDED.previous_close,
                    day_open = EXCLUDED.day_open,
                    day_high = EXCLUDED.day_high,
                    day_low = EXCLUDED.day_low,
                    fifty_two_week_high = EXCLUDED.fifty_two_week_high,
                    fifty_two_week_low = EXCLUDED.fifty_two_week_low,
                    volume = EXCLUDED.volume,
                    volatility = EXCLUDED.volatility,
                    drift = EXCLUDED.drift,
                    market_cap_billions = EXCLUDED.market_cap_billions,
                    updated_at = EXCLUDED.updated_at
                """
                : """
                MERGE INTO stocks (
                    symbol, company_name, sector, currency, exchange, current_price, previous_close,
                    day_open, day_high, day_low, fifty_two_week_high, fifty_two_week_low,
                    volume, volatility, drift, market_cap_billions, updated_at
                ) KEY (symbol) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            conn.setAutoCommit(false);
            for (StockSnapshot s : snapshots) {
                bindStockSnapshot(ps, s);
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to batch-update stock quotes", ex);
        }
    }

    public void insertPriceTicksBatch(List<SymbolTick> ticks) throws PersistenceException {
        if (ticks.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO price_history (symbol, tick_time, open_price, high_price, low_price, close_price, volume)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            conn.setAutoCommit(false);
            for (SymbolTick st : ticks) {
                PriceTick t = st.tick();
                ps.setString(1, st.symbol());
                ps.setObject(2, DatabaseManager.toUtcOffset(t.timestamp()));
                ps.setBigDecimal(3, t.open());
                ps.setBigDecimal(4, t.high());
                ps.setBigDecimal(5, t.low());
                ps.setBigDecimal(6, t.close());
                ps.setLong(7, t.volume());
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to persist price history ticks", ex);
        }
    }

    public List<PriceTick> findRecentHistory(String symbol, int limit) throws PersistenceException {
        String sql = """
                SELECT tick_time, open_price, high_price, low_price, close_price, volume
                FROM price_history
                WHERE symbol = ?
                ORDER BY id DESC
                LIMIT ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, symbol);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                List<PriceTick> reversed = new ArrayList<>();
                while (rs.next()) {
                    reversed.add(new PriceTick(
                            DatabaseManager.readInstant(rs, "tick_time"),
                            rs.getBigDecimal("open_price"),
                            rs.getBigDecimal("high_price"),
                            rs.getBigDecimal("low_price"),
                            rs.getBigDecimal("close_price"),
                            rs.getLong("volume")
                    ));
                }
                Collections.reverse(reversed);
                return reversed;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch price history for " + symbol, ex);
        }
    }

    private static void bindStockSnapshot(PreparedStatement ps, StockSnapshot s) throws SQLException {
        ps.setString(1, s.symbol());
        ps.setString(2, s.companyName());
        ps.setString(3, s.sector());
        ps.setString(4, s.currency() != null ? s.currency() : "INR");
        ps.setString(5, s.exchange() != null ? s.exchange() : "NSE");
        ps.setBigDecimal(6, s.currentPrice());
        ps.setBigDecimal(7, s.previousClose());
        ps.setBigDecimal(8, s.dayOpen());
        ps.setBigDecimal(9, s.dayHigh());
        ps.setBigDecimal(10, s.dayLow());
        ps.setBigDecimal(11, s.fiftyTwoWeekHigh() != null ? s.fiftyTwoWeekHigh() : s.dayHigh());
        ps.setBigDecimal(12, s.fiftyTwoWeekLow() != null ? s.fiftyTwoWeekLow() : s.dayLow());
        ps.setLong(13, s.volume());
        ps.setDouble(14, s.volatility());
        ps.setDouble(15, s.drift());
        ps.setDouble(16, s.marketCapBillions());
        ps.setObject(17, DatabaseManager.toUtcOffset(s.updatedAt()));
    }
}

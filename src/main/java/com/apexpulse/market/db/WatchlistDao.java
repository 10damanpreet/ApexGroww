package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.WatchlistRecord;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JDBC repository managing named user watchlists and saved stock items. */
public class WatchlistDao {
    private final DatabaseManager db;

    public WatchlistDao(DatabaseManager db) {
        this.db = db;
    }

    public List<WatchlistRecord> findByUser(long userId) throws PersistenceException {
        String wlSql = "SELECT id, user_id, name, created_at FROM watchlists WHERE user_id = ? ORDER BY id ASC";
        String itemSql = """
                SELECT wi.watchlist_id, wi.symbol
                FROM watchlist_items wi
                JOIN watchlists w ON w.id = wi.watchlist_id
                WHERE w.user_id = ?
                ORDER BY wi.added_at ASC
                """;
        try (Connection conn = db.getConnection()) {
            Map<Long, List<String>> itemsByList = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(itemSql)) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        itemsByList
                                .computeIfAbsent(rs.getLong("watchlist_id"), k -> new ArrayList<>())
                                .add(rs.getString("symbol"));
                    }
                }
            }

            List<WatchlistRecord> lists = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(wlSql)) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long wlId = rs.getLong("id");
                        lists.add(new WatchlistRecord(
                                wlId,
                                rs.getLong("user_id"),
                                rs.getString("name"),
                                List.copyOf(itemsByList.getOrDefault(wlId, List.of())),
                                DatabaseManager.readInstant(rs, "created_at")
                        ));
                    }
                }
            }
            return lists;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch watchlists", ex);
        }
    }

    public WatchlistRecord createWatchlist(long userId, String name) throws PersistenceException {
        String cleanName = name.trim();
        Instant now = Instant.now();
        String sql = "INSERT INTO watchlists (user_id, name, created_at) VALUES (?, ?, ?)";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, userId);
            ps.setString(2, cleanName);
            ps.setObject(3, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new WatchlistRecord(id, userId, cleanName, List.of(), now);
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Watchlist already exists or could not be created: " + ex.getMessage(), ex);
        }
    }

    public void addSymbol(long watchlistId, long userId, String symbol) throws PersistenceException {
        String verifySql = "SELECT id FROM watchlists WHERE id = ? AND user_id = ?";
        String sql = db.isPostgres()
                ? """
                INSERT INTO watchlist_items (watchlist_id, symbol, added_at) VALUES (?, ?, ?)
                ON CONFLICT (watchlist_id, symbol) DO UPDATE SET added_at = EXCLUDED.added_at
                """
                : "MERGE INTO watchlist_items (watchlist_id, symbol, added_at) KEY (watchlist_id, symbol) VALUES (?, ?, ?)";
        try (Connection conn = db.getConnection()) {
            try (PreparedStatement check = conn.prepareStatement(verifySql)) {
                check.setLong(1, watchlistId);
                check.setLong(2, userId);
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        throw new PersistenceException("Watchlist not found for user", null);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, watchlistId);
                ps.setString(2, symbol.trim().toUpperCase());
                ps.setObject(3, DatabaseManager.toUtcOffset(Instant.now()));
                ps.executeUpdate();
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to add stock to watchlist", ex);
        }
    }

    public void removeSymbol(long watchlistId, long userId, String symbol) throws PersistenceException {
        String sql = """
                DELETE FROM watchlist_items
                WHERE watchlist_id = ? AND symbol = ?
                  AND EXISTS (SELECT 1 FROM watchlists w WHERE w.id = ? AND w.user_id = ?)
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, watchlistId);
            ps.setString(2, symbol.trim().toUpperCase());
            ps.setLong(3, watchlistId);
            ps.setLong(4, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to remove stock from watchlist", ex);
        }
    }

    public void deleteWatchlist(long watchlistId, long userId) throws PersistenceException {
        String sql = "DELETE FROM watchlists WHERE id = ? AND user_id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, watchlistId);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to delete watchlist", ex);
        }
    }
}

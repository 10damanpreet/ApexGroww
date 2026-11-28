package com.apexpulse.market.db;

import com.apexpulse.market.exception.DuplicateUserException;
import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.exception.UserNotFoundException;
import com.apexpulse.market.model.UserAccount;
import com.apexpulse.market.security.PanProtector;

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
 * JDBC repository managing Demat accounts, AES-GCM encrypted optional KYC attributes,
 * keyed HMAC PAN fingerprints, OWASP PBKDF2 credentials, lockout state, RBAC roles,
 * reserved limit-order margin, and DPDP data export/deletion.
 */
public class UserDao {
    public record AuthRecord(
            UserAccount account,
            String passwordHash,
            int failedAttempts,
            Instant lockedUntil
    ) {
    }

    private final DatabaseManager db;

    public UserDao(DatabaseManager db) {
        this.db = db;
    }

    public List<UserAccount> findAll() throws PersistenceException {
        String sql = """
                SELECT id, username, display_name, pan_number, phone, email, demat_id, role,
                       must_change_password, consent_given, cash_balance, reserved_cash, created_at
                FROM users ORDER BY id ASC
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<UserAccount> result = new ArrayList<>();
            while (rs.next()) {
                result.add(mapRow(rs));
            }
            return result;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch users", ex);
        }
    }

    public Optional<UserAccount> findById(Connection conn, long userId) throws SQLException {
        String sql = """
                SELECT id, username, display_name, pan_number, phone, email, demat_id, role,
                       must_change_password, consent_given, cash_balance, reserved_cash, created_at
                FROM users WHERE id = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public UserAccount getById(long userId) throws PersistenceException, UserNotFoundException {
        try (Connection conn = db.getConnection()) {
            return findById(conn, userId).orElseThrow(() -> new UserNotFoundException(userId));
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to fetch user " + userId, ex);
        }
    }

    public Optional<UserAccount> findByUsername(String username) throws PersistenceException {
        return findAuthRecordByUsername(username).map(AuthRecord::account);
    }

    public Optional<AuthRecord> findAuthRecordByUsername(String username) throws PersistenceException {
        String sql = """
                SELECT id, username, display_name, pan_number, phone, email, demat_id, role,
                       must_change_password, consent_given, cash_balance, reserved_cash, created_at,
                       pin_hash, failed_attempts, locked_until
                FROM users
                WHERE LOWER(username) = LOWER(?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Instant lockedUntil = rs.getObject("locked_until") != null
                        ? DatabaseManager.readInstant(rs, "locked_until")
                        : null;
                return Optional.of(new AuthRecord(
                        mapRow(rs),
                        rs.getString("pin_hash"),
                        rs.getInt("failed_attempts"),
                        lockedUntil
                ));
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to query Demat credentials", ex);
        }
    }

    public Optional<AuthRecord> findAuthRecordById(long userId) throws PersistenceException {
        String sql = """
                SELECT id, username, display_name, pan_number, phone, email, demat_id, role,
                       must_change_password, consent_given, cash_balance, reserved_cash, created_at,
                       pin_hash, failed_attempts, locked_until
                FROM users WHERE id = ?
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Instant lockedUntil = rs.getObject("locked_until") != null
                        ? DatabaseManager.readInstant(rs, "locked_until")
                        : null;
                return Optional.of(new AuthRecord(
                        mapRow(rs),
                        rs.getString("pin_hash"),
                        rs.getInt("failed_attempts"),
                        lockedUntil
                ));
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed to query account credentials", ex);
        }
    }

    public void updateLoginSecurityState(long userId, int failedAttempts, Instant lockedUntil, String upgradedHash)
            throws PersistenceException {
        String sql = upgradedHash != null
                ? "UPDATE users SET failed_attempts = ?, locked_until = ?, pin_hash = ? WHERE id = ?"
                : "UPDATE users SET failed_attempts = ?, locked_until = ? WHERE id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, failedAttempts);
            if (lockedUntil != null) {
                ps.setObject(2, DatabaseManager.toUtcOffset(lockedUntil));
            } else {
                ps.setNull(2, Types.TIMESTAMP_WITH_TIMEZONE);
            }
            if (upgradedHash != null) {
                ps.setString(3, upgradedHash);
                ps.setLong(4, userId);
            } else {
                ps.setLong(3, userId);
            }
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed updating user login lockout state", ex);
        }
    }

    public void updatePasswordAndResetFlag(long userId, String newHash, boolean mustChange) throws PersistenceException {
        String sql = "UPDATE users SET pin_hash = ?, must_change_password = ?, failed_attempts = 0, locked_until = NULL WHERE id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newHash);
            ps.setBoolean(2, mustChange);
            ps.setLong(3, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed updating password", ex);
        }
    }

    public void updateRole(long userId, String role) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET role = ? WHERE id = ?")) {
            ps.setString(1, role.trim().toUpperCase());
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed updating user role", ex);
        }
    }

    public String readDecryptedPanForExport(long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT pan_encrypted, pan_number FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return "";
                String enc = rs.getString("pan_encrypted");
                String dec = PanProtector.decryptPan(enc);
                return dec != null && !dec.isBlank() ? dec : rs.getString("pan_number");
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed reading encrypted KYC attribute", ex);
        }
    }

    public boolean deleteUser(long userId) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed deleting Demat account #" + userId, ex);
        }
    }

    public UserAccount create(
            String username, String displayName, String panNumber, String phone,
            String dematId, String passwordHash, BigDecimal initialCash
    ) throws PersistenceException, DuplicateUserException {
        return create(username, displayName, panNumber, phone, "", dematId, passwordHash,
                "USER", false, true, initialCash);
    }

    public UserAccount create(
            String username,
            String displayName,
            String panNumber,
            String phone,
            String email,
            String dematId,
            String passwordHash,
            String role,
            boolean mustChangePassword,
            boolean consentGiven,
            BigDecimal initialCash
    ) throws PersistenceException, DuplicateUserException {
        String cleanUser = username.trim().toLowerCase();
        String cleanDisplay = displayName.trim();
        String rawPan = panNumber != null ? panNumber.trim().toUpperCase() : "";
        String maskedPan = rawPan.isBlank() ? "" : PanProtector.maskPan(rawPan);
        String panEncrypted = rawPan.isBlank() ? "" : PanProtector.encryptPan(rawPan);
        String panFingerprint = rawPan.isBlank() ? "" : PanProtector.fingerprintPan(rawPan);
        String cleanPhone = phone != null ? phone.trim() : "";
        String cleanEmail = email != null ? email.trim() : "";
        String cleanDemat = dematId != null ? dematId.trim() : "";
        String cleanRole = (role != null && !role.isBlank()) ? role.trim().toUpperCase() : "USER";
        String cleanHash = passwordHash != null ? passwordHash : "";
        Instant now = Instant.now();

        String sql = """
                INSERT INTO users (username, display_name, pan_number, pan_encrypted, pan_fingerprint,
                                   phone, email, demat_id, role, must_change_password, consent_given,
                                   pin_hash, cash_balance, reserved_cash, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0.00, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, cleanUser);
            ps.setString(2, cleanDisplay);
            ps.setString(3, maskedPan);
            ps.setString(4, panEncrypted);
            ps.setString(5, panFingerprint);
            ps.setString(6, cleanPhone);
            ps.setString(7, cleanEmail);
            ps.setString(8, cleanDemat);
            ps.setString(9, cleanRole);
            ps.setBoolean(10, mustChangePassword);
            ps.setBoolean(11, consentGiven);
            ps.setString(12, cleanHash);
            ps.setBigDecimal(13, initialCash);
            ps.setObject(14, DatabaseManager.toUtcOffset(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new PersistenceException("User insert did not yield generated ID", null);
                }
                return new UserAccount(
                        keys.getLong(1), cleanUser, cleanDisplay, maskedPan, cleanPhone, cleanEmail, cleanDemat,
                        cleanRole, mustChangePassword, consentGiven, initialCash, BigDecimal.ZERO, now);
            }
        } catch (SQLException ex) {
            if ("23505".equals(ex.getSQLState())) {
                throw new DuplicateUserException(cleanUser);
            }
            throw new PersistenceException("Failed to create Demat account", ex);
        }
    }

    public void updateCashBalance(Connection conn, long userId, BigDecimal newBalance) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET cash_balance = ? WHERE id = ?")) {
            ps.setBigDecimal(1, newBalance);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    public void updateReservedCash(Connection conn, long userId, BigDecimal reservedCash) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET reserved_cash = ? WHERE id = ?")) {
            ps.setBigDecimal(1, reservedCash != null ? reservedCash.max(BigDecimal.ZERO) : BigDecimal.ZERO);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    private static UserAccount mapRow(ResultSet rs) throws SQLException {
        return new UserAccount(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("pan_number"),
                rs.getString("phone"),
                rs.getString("email"),
                rs.getString("demat_id"),
                rs.getString("role"),
                rs.getBoolean("must_change_password"),
                rs.getBoolean("consent_given"),
                rs.getBigDecimal("cash_balance"),
                rs.getBigDecimal("reserved_cash"),
                DatabaseManager.readInstant(rs, "created_at")
        );
    }
}

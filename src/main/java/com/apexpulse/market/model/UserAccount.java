package com.apexpulse.market.model;

import com.apexpulse.market.security.PanProtector;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;

/**
 * Thread-safe Demat investor account entity supporting optional encrypted KYC attributes,
 * role-based access (USER/ADMIN), forced password reset tracking, reserved limit funds, and synchronized cash balance.
 */
public class UserAccount {
    private final long id;
    private final String username;
    private final String displayName;
    private final String panNumber;
    private final String phone;
    private final String email;
    private final String dematId;
    private volatile String role;
    private volatile boolean mustChangePassword;
    private final boolean consentGiven;
    private BigDecimal cashBalance;
    private BigDecimal reservedCash;
    private final Instant createdAt;

    public UserAccount(
            long id,
            String username,
            String displayName,
            String panNumber,
            String phone,
            String dematId,
            BigDecimal cashBalance,
            Instant createdAt
    ) {
        this(id, username, displayName, panNumber, phone, "", dematId, "USER", false, true,
                cashBalance, BigDecimal.ZERO, createdAt);
    }

    public UserAccount(
            long id,
            String username,
            String displayName,
            String panNumber,
            String phone,
            String email,
            String dematId,
            String role,
            boolean mustChangePassword,
            boolean consentGiven,
            BigDecimal cashBalance,
            BigDecimal reservedCash,
            Instant createdAt
    ) {
        this.id = id;
        this.username = Objects.requireNonNull(username, "username must not be null").trim();
        this.displayName = Objects.requireNonNull(displayName, "displayName must not be null").trim();
        this.panNumber = panNumber != null ? panNumber.trim().toUpperCase() : "";
        this.phone = phone != null ? phone.trim() : "";
        this.email = email != null ? email.trim() : "";
        this.dematId = dematId != null ? dematId.trim() : "";
        this.role = (role != null && !role.isBlank()) ? role.trim().toUpperCase() : "USER";
        this.mustChangePassword = mustChangePassword;
        this.consentGiven = consentGiven;
        this.cashBalance = Objects.requireNonNull(cashBalance, "cashBalance must not be null")
                .setScale(2, RoundingMode.HALF_UP);
        this.reservedCash = reservedCash != null
                ? reservedCash.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        this.createdAt = createdAt != null ? createdAt : Instant.now();
    }

    public long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getPanNumber() {
        return panNumber;
    }

    public String getPhone() {
        return phone;
    }

    public String getEmail() {
        return email;
    }

    public String getDematId() {
        return dematId;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = (role != null && !role.isBlank()) ? role.trim().toUpperCase() : "USER";
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public void setMustChangePassword(boolean mustChangePassword) {
        this.mustChangePassword = mustChangePassword;
    }

    public boolean isConsentGiven() {
        return consentGiven;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public synchronized BigDecimal getCashBalance() {
        return cashBalance;
    }

    public synchronized void setCashBalance(BigDecimal cashBalance) {
        if (cashBalance == null || cashBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Cash balance cannot be negative");
        }
        this.cashBalance = cashBalance.setScale(2, RoundingMode.HALF_UP);
    }

    public synchronized BigDecimal getReservedCash() {
        return reservedCash;
    }

    public synchronized void setReservedCash(BigDecimal reservedCash) {
        this.reservedCash = reservedCash != null
                ? reservedCash.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    public synchronized BigDecimal getAvailableCash() {
        return cashBalance.subtract(reservedCash).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    public synchronized void credit(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Credit amount must be positive");
        }
        this.cashBalance = this.cashBalance.add(amount).setScale(2, RoundingMode.HALF_UP);
    }

    public synchronized void debit(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Debit amount must be positive");
        }
        BigDecimal next = this.cashBalance.subtract(amount).setScale(2, RoundingMode.HALF_UP);
        if (next.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalStateException("Insufficient cash balance for synchronized debit");
        }
        this.cashBalance = next;
    }

    public UserAccountSnapshot snapshot() {
        BigDecimal cash = getCashBalance();
        BigDecimal reserved = getReservedCash();
        BigDecimal avail = cash.subtract(reserved).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        return new UserAccountSnapshot(
                id, username, displayName, PanProtector.maskPan(panNumber),
                PanProtector.maskPhone(phone), email, dematId, role, mustChangePassword,
                consentGiven, cash, reserved, avail, createdAt
        );
    }

    public record UserAccountSnapshot(
            long id,
            String username,
            String displayName,
            String panNumber,
            String phone,
            String email,
            String dematId,
            String role,
            boolean mustChangePassword,
            boolean consentGiven,
            BigDecimal cashBalance,
            BigDecimal reservedCash,
            BigDecimal availableCashBalance,
            Instant createdAt
    ) {
        public UserAccountSnapshot(
                long id, String username, String displayName, String panNumber,
                String phone, String dematId, BigDecimal cashBalance, Instant createdAt
        ) {
            this(id, username, displayName, panNumber, phone, "", dematId, "USER", false, true,
                    cashBalance, BigDecimal.ZERO, cashBalance, createdAt);
        }
    }
}

package com.apexpulse.market.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;

/**
 * OWASP-aligned password hashing using PBKDF2WithHmacSHA256 with 600,000 iterations
 * and a 16-byte per-user salt, transparently upgrading older 65,536-iteration or SHA-256 hashes on sign-in.
 */
public final class PasswordHasher {
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int RECOMMENDED_ITERATIONS = 600_000;
    private static final int KEY_LENGTH_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final SecureRandom RNG = new SecureRandom();

    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "password", "password1", "password123", "12345678", "123456789", "qwerty123",
            "welcome1", "admin123", "india123", "test1234", "letmein1", "passw0rd",
            "qwertyui", "iloveyou1", "abc12345", "apex1234"
    );

    private PasswordHasher() {
    }

    public static String hashPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Password must not be blank");
        }
        byte[] salt = new byte[SALT_BYTES];
        RNG.nextBytes(salt);
        byte[] digest = pbkdf2(rawPassword.trim().toCharArray(), salt, RECOMMENDED_ITERATIONS, KEY_LENGTH_BITS);
        HexFormat hex = HexFormat.of();
        return "pbkdf2$" + RECOMMENDED_ITERATIONS + "$" + hex.formatHex(salt) + "$" + hex.formatHex(digest);
    }

    public static boolean needsRehash(String storedHash) {
        return storedHash == null || !storedHash.startsWith("pbkdf2$" + RECOMMENDED_ITERATIONS + "$");
    }

    public static boolean verify(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        String candidate = rawPassword.trim();
        if (storedHash.startsWith("pbkdf2$")) {
            String[] parts = storedHash.split("\\$");
            if (parts.length != 4) return false;
            int iters = Integer.parseInt(parts[1]);
            byte[] salt = HexFormat.of().parseHex(parts[2]);
            byte[] expected = HexFormat.of().parseHex(parts[3]);
            byte[] actual = pbkdf2(candidate.toCharArray(), salt, iters, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        }
        byte[] legacyActual = sha256(candidate.getBytes(StandardCharsets.UTF_8));
        byte[] legacyExpected;
        try {
            legacyExpected = HexFormat.of().parseHex(storedHash.trim());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return MessageDigest.isEqual(legacyExpected, legacyActual);
    }

    public static boolean isStrongPassword(String raw) {
        return isStrongPassword(raw, null);
    }

    public static boolean isStrongPassword(String raw, String username) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (trimmed.length() < 8) return false;
        String lower = trimmed.toLowerCase();
        if (COMMON_PASSWORDS.contains(lower)) return false;
        if (username != null && !username.isBlank() && lower.contains(username.trim().toLowerCase())) {
            return false;
        }
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (char c : trimmed.toCharArray()) {
            if (Character.isLetter(c)) hasLetter = true;
            if (Character.isDigit(c)) hasDigit = true;
        }
        return hasLetter && hasDigit;
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyBits) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
            SecretKeyFactory skf = SecretKeyFactory.getInstance(ALGORITHM);
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception ex) {
            throw new IllegalStateException("PBKDF2 password hashing failed", ex);
        }
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String sha256Hex(String text) {
        return HexFormat.of().formatHex(sha256(text.getBytes(StandardCharsets.UTF_8)));
    }
}

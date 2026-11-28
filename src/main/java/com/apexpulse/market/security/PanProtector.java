package com.apexpulse.market.security;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Protects sensitive KYC attributes:
 * - AES-256-GCM authenticated encryption at rest for optional PAN card values
 * - Server-secret HmacSHA256 keyed fingerprints (prevents small-keyspace PAN brute-force)
 * - Display masking for PAN and phone numbers before API/audit serialization
 */
public final class PanProtector {
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom RNG = new SecureRandom();
    private static volatile byte[] serverSecret = initializeEphemeralKey();

    private PanProtector() {
    }

    private static byte[] initializeEphemeralKey() {
        String env = System.getenv("APEXPULSE_SECRET_KEY");
        if (env != null && !env.isBlank()) {
            return PasswordHasher.sha256(env.trim().getBytes(StandardCharsets.UTF_8));
        }
        byte[] key = new byte[32];
        RNG.nextBytes(key);
        return key;
    }

    /** Loads or creates a persistent 256-bit server secret in the protected data directory. */
    public static synchronized void initializePersistentKey(Path dataDir) {
        String env = System.getenv("APEXPULSE_SECRET_KEY");
        if (env != null && !env.isBlank()) {
            serverSecret = PasswordHasher.sha256(env.trim().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (dataDir == null) return;
        try {
            Files.createDirectories(dataDir);
            Path keyFile = dataDir.resolve(".apex_server.key");
            if (Files.exists(keyFile)) {
                byte[] loaded = HexFormat.of().parseHex(Files.readString(keyFile, StandardCharsets.UTF_8).trim());
                if (loaded.length == 32) {
                    serverSecret = loaded;
                    return;
                }
            }
            byte[] fresh = new byte[32];
            RNG.nextBytes(fresh);
            Files.writeString(keyFile, HexFormat.of().formatHex(fresh), StandardCharsets.UTF_8);
            serverSecret = fresh;
        } catch (Exception ignored) {
            // Retain process secret if filesystem is read-only
        }
    }

    public static String encryptPan(String rawPan) {
        if (rawPan == null || rawPan.isBlank()) {
            return "";
        }
        String clean = rawPan.trim().toUpperCase();
        if (clean.contains("*")) {
            return "";
        }
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            RNG.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey key = new SecretKeySpec(serverSecret, "AES");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(clean.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder b64 = Base64.getEncoder();
            return "v1:" + b64.encodeToString(iv) + ":" + b64.encodeToString(ciphertext);
        } catch (Exception ex) {
            throw new IllegalStateException("PAN AES-GCM encryption failed", ex);
        }
    }

    public static String decryptPan(String encryptedPayload) {
        if (encryptedPayload == null || encryptedPayload.isBlank() || !encryptedPayload.startsWith("v1:")) {
            return "";
        }
        try {
            String[] parts = encryptedPayload.split(":");
            if (parts.length != 3) return "";
            Base64.Decoder dec = Base64.getDecoder();
            byte[] iv = dec.decode(parts[1]);
            byte[] cipherBytes = dec.decode(parts[2]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey key = new SecretKeySpec(serverSecret, "AES");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return "";
        }
    }

    public static String maskPan(String rawPan) {
        if (rawPan == null || rawPan.isBlank()) {
            return "";
        }
        String clean = rawPan.trim().toUpperCase();
        if (clean.contains("*")) {
            return clean;
        }
        if (clean.length() < 6) {
            return "*****" + clean.charAt(clean.length() - 1);
        }
        return clean.substring(0, 5) + "****" + clean.substring(clean.length() - 1);
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "";
        }
        String clean = phone.trim();
        if (clean.length() <= 4) {
            return clean;
        }
        return "******" + clean.substring(clean.length() - 4);
    }

    /** Computes keyed HMAC-SHA256 fingerprint using the server secret (resistant to PAN dictionary attacks). */
    public static String fingerprintPan(String rawPan) {
        if (rawPan == null || rawPan.isBlank() || rawPan.contains("*")) {
            return "";
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(serverSecret, "HmacSHA256"));
            byte[] digest = mac.doFinal(("PAN:" + rawPan.trim().toUpperCase()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }
}

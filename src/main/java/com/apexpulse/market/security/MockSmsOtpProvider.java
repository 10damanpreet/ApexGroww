package com.apexpulse.market.security;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Educational in-memory mock SMS OTP provider with 5-minute TTL, retry limit (max 3),
 * and SecureRandom 6-digit codes. Replace with Twilio/MSG91 implementation cleanly via OtpProvider.
 */
public class MockSmsOtpProvider implements OtpProvider {
    private static final long TTL_SECONDS = 300;
    private static final int MAX_ATTEMPTS = 3;
    private static final SecureRandom RNG = new SecureRandom();

    private record Challenge(
            String code,
            String purpose,
            Instant expiresAt,
            AtomicInteger attempts
    ) {
    }

    private final ConcurrentHashMap<String, Challenge> challenges = new ConcurrentHashMap<>();

    @Override
    public OtpIssueResult issueOtp(String targetPhoneOrKey, String purpose) {
        String code = String.format("%06d", RNG.nextInt(1_000_000));
        String challengeId = UUID.randomUUID().toString();
        String normPurpose = purpose == null ? "GENERAL" : purpose.trim().toUpperCase();
        challenges.put(challengeId, new Challenge(code, normPurpose, Instant.now().plusSeconds(TTL_SECONDS), new AtomicInteger(0)));
        // Prune stale challenges lazily
        Instant now = Instant.now();
        challenges.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
        return new OtpIssueResult(challengeId, PanProtector.maskPhone(targetPhoneOrKey), code, TTL_SECONDS);
    }

    @Override
    public boolean verifyOtp(String challengeId, String code, String purpose) {
        if (challengeId == null || code == null) return false;
        Challenge ch = challenges.get(challengeId.trim());
        if (ch == null) return false;
        if (Instant.now().isAfter(ch.expiresAt())) {
            challenges.remove(challengeId.trim());
            return false;
        }
        String normPurpose = purpose == null ? "GENERAL" : purpose.trim().toUpperCase();
        if (!ch.purpose().equals(normPurpose)) return false;
        if (ch.attempts().incrementAndGet() > MAX_ATTEMPTS) {
            challenges.remove(challengeId.trim());
            return false;
        }
        boolean ok = ch.code().equals(code.trim());
        if (ok) {
            challenges.remove(challengeId.trim());
        }
        return ok;
    }
}

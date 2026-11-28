package com.apexpulse.market.model;

import java.time.Instant;

/** Persisted outbox record of an email or Web Push alert delivered for offline users. */
public record AlertNotification(
        long id,
        long userId,
        String channel,
        String recipient,
        String symbol,
        String subject,
        String message,
        String status,
        Instant createdAt
) {
}

package com.apexpulse.market.model;

import java.time.Instant;

/** Live or last-closed exchange session state displayed like Groww (e.g. NSE Open vs Closed @ 3:30 PM IST). */
public record MarketSessionStatus(
        boolean exchangeOpen,
        String statusBadge,
        String detailMessage,
        Instant lastTradedAt,
        Instant sessionStart,
        Instant sessionEnd
) {
}

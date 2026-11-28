package com.apexpulse.market.model;

import java.time.Instant;
import java.util.List;

/** User-owned named watchlist stored in H2 JDBC (e.g. "My Watchlist", "Long Term Tech"). */
public record WatchlistRecord(
        long id,
        long userId,
        String name,
        List<String> symbols,
        Instant createdAt
) {
}

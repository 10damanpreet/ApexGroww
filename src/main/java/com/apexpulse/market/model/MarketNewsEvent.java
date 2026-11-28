package com.apexpulse.market.model;

import java.time.Instant;

/** Simulated market news catalyst affecting a stock or sector. */
public record MarketNewsEvent(
        long id,
        String headline,
        String sector,
        String symbol,
        double impactPercent,
        Instant timestamp
) {
}

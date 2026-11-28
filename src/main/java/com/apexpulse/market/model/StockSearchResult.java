package com.apexpulse.market.model;

/** Search autocomplete match returned by real-time stock search. */
public record StockSearchResult(
        String symbol,
        String shortName,
        String longName,
        String exchange,
        String sector,
        boolean trackedLocally
) {
}

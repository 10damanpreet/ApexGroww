package com.apexpulse.market.io;

import com.apexpulse.market.model.MarketIndexQuote;
import com.apexpulse.market.model.StockSearchResult;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Data provider contract decoupling market engines from specific vendor HTTP APIs (e.g. Yahoo Finance),
 * enabling fallback providers, retries, caching, and delayed-quote indicators.
 */
public interface MarketDataProvider {
    Optional<YahooFinanceFeedClient.LiveChartData> fetchChart(String symbol, String uiRange);

    Optional<MarketIndexQuote> fetchIndexQuote(String symbol, String displayName);

    List<StockSearchResult> searchEquities(String query, Set<String> localSymbols);

    String getProviderName();
}

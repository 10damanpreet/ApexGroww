package com.apexpulse.market.io;

import com.apexpulse.market.model.MarketIndexQuote;
import com.apexpulse.market.model.StockSearchResult;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Decorator wrapping MarketDataProvider implementations with exponential-backoff retries,
 * multi-provider failover, response caching, and real-time stale/delayed quote diagnostics.
 */
public class ResilientMarketDataProvider implements MarketDataProvider {
    public record ProviderHealth(
            String activeProvider,
            long dataDelaySeconds,
            boolean stale,
            int consecutiveFailures,
            Instant lastFreshAt
    ) {
    }

    private record CachedChart(YahooFinanceFeedClient.LiveChartData data, Instant at) {
        boolean fresh(long ttlSeconds) {
            return Instant.now().isBefore(at.plusSeconds(ttlSeconds));
        }
    }

    private final List<MarketDataProvider> providers;
    private final ConcurrentHashMap<String, CachedChart> chartCache = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> lastSuccessAt = new AtomicReference<>(Instant.now());
    private final AtomicReference<String> lastProviderUsed = new AtomicReference<>("Yahoo Finance India/NSE");
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);

    public ResilientMarketDataProvider(List<MarketDataProvider> providers) {
        this.providers = providers == null ? List.of() : List.copyOf(providers);
    }

    @Override
    public String getProviderName() {
        return lastProviderUsed.get();
    }

    public ProviderHealth getHealth() {
        Instant last = lastSuccessAt.get();
        long delay = Math.max(0L, Duration.between(last, Instant.now()).getSeconds());
        boolean stale = consecutiveFailures.get() >= 3 || delay > 120L;
        return new ProviderHealth(lastProviderUsed.get(), delay, stale, consecutiveFailures.get(), last);
    }

    @Override
    public Optional<YahooFinanceFeedClient.LiveChartData> fetchChart(String symbol, String uiRange) {
        String key = (symbol + "::" + (uiRange == null ? "1D" : uiRange)).toUpperCase();
        long ttl = "1D".equalsIgnoreCase(uiRange) ? 4L : 180L;
        CachedChart cached = chartCache.get(key);
        if (cached != null && cached.fresh(ttl)) {
            return Optional.of(cached.data());
        }

        long[] backoffsMs = {120L, 300L};
        for (MarketDataProvider provider : providers) {
            for (int attempt = 0; attempt <= backoffsMs.length; attempt++) {
                try {
                    Optional<YahooFinanceFeedClient.LiveChartData> result = provider.fetchChart(symbol, uiRange);
                    if (result.isPresent()) {
                        chartCache.put(key, new CachedChart(result.get(), Instant.now()));
                        lastSuccessAt.set(Instant.now());
                        lastProviderUsed.set(provider.getProviderName());
                        consecutiveFailures.set(0);
                        return result;
                    }
                } catch (Exception ignored) {
                }
                if (attempt < backoffsMs.length) {
                    try {
                        Thread.sleep(backoffsMs[attempt]);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        consecutiveFailures.incrementAndGet();
        return cached != null ? Optional.of(cached.data()) : Optional.empty();
    }

    @Override
    public Optional<MarketIndexQuote> fetchIndexQuote(String symbol, String displayName) {
        for (MarketDataProvider provider : providers) {
            Optional<MarketIndexQuote> res = provider.fetchIndexQuote(symbol, displayName);
            if (res.isPresent()) {
                lastSuccessAt.set(Instant.now());
                lastProviderUsed.set(provider.getProviderName());
                consecutiveFailures.set(0);
                return res;
            }
        }
        consecutiveFailures.incrementAndGet();
        return Optional.empty();
    }

    @Override
    public List<StockSearchResult> searchEquities(String query, Set<String> localSymbols) {
        for (MarketDataProvider provider : providers) {
            List<StockSearchResult> res = provider.searchEquities(query, localSymbols);
            if (!res.isEmpty()) {
                return res;
            }
        }
        return List.of();
    }
}

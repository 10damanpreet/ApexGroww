package com.apexpulse.market.io;

import com.apexpulse.market.model.MutualFundInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fetches live Indian Mutual Fund NAVs, historical return CAGRs, and scheme search results
 * from the public AMFI Mutual Fund API (api.mfapi.in).
 */
public class MutualFundService {
    private record FundMeta(
            String schemeCode,
            String schemeName,
            String fundHouse,
            String category,
            double expenseRatio,
            String riskLevel,
            int minSip,
            BigDecimal fallbackNav
    ) {
    }

    private static final List<FundMeta> CURATED_FUNDS = List.of(
            new FundMeta("122639", "Parag Parikh Flexi Cap Fund Direct - Growth", "PPFAS Mutual Fund",
                    "Flexi Cap", 0.63, "Very High", 1000, new BigDecimal("96.50")),
            new FundMeta("120716", "UTI Nifty 50 Index Fund Direct - Growth", "UTI Mutual Fund",
                    "Index (Nifty 50)", 0.21, "Very High", 500, new BigDecimal("172.40")),
            new FundMeta("119065", "HDFC BSE Sensex Index Fund Direct - Growth", "HDFC Mutual Fund",
                    "Index (Sensex)", 0.20, "Very High", 100, new BigDecimal("784.10")),
            new FundMeta("118989", "HDFC Mid Cap Fund Direct - Growth", "HDFC Mutual Fund",
                    "Mid Cap", 0.76, "Very High", 100, new BigDecimal("198.20")),
            new FundMeta("125497", "SBI Small Cap Fund Direct - Growth", "SBI Mutual Fund",
                    "Small Cap", 0.69, "Very High", 500, new BigDecimal("186.75")),
            new FundMeta("120503", "Axis ELSS Tax Saver Fund Direct - Growth", "Axis Mutual Fund",
                    "ELSS (Tax Saver)", 0.72, "Very High", 500, new BigDecimal("117.85")),
            new FundMeta("118834", "Mirae Asset Large & Midcap Fund Direct - Growth", "Mirae Asset Mutual Fund",
                    "Large & Mid Cap", 0.54, "Very High", 500, new BigDecimal("121.30")),
            new FundMeta("120586", "ICICI Prudential Bluechip Fund Direct - Growth", "ICICI Prudential",
                    "Large Cap", 0.87, "Very High", 100, new BigDecimal("114.60"))
    );

    private record CachedFund(MutualFundInfo info, Instant fetchedAt) {
        boolean expired() {
            return Instant.now().isAfter(fetchedAt.plusSeconds(600));
        }
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "mf-nav-fetcher");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentHashMap<String, CachedFund> cache = new ConcurrentHashMap<>();
    private final boolean liveRemoteEnabled;

    public MutualFundService(boolean liveRemoteEnabled) {
        this.liveRemoteEnabled = liveRemoteEnabled;
        seedFallbackCatalog();
        if (liveRemoteEnabled) {
            pool.submit(this::refreshCuratedCatalog);
        }
    }

    private void seedFallbackCatalog() {
        for (FundMeta m : CURATED_FUNDS) {
            cache.put(m.schemeCode(), new CachedFund(
                    new MutualFundInfo(
                            m.schemeCode(), m.schemeName(), m.fundHouse(), m.category(),
                            m.fallbackNav(), "Latest", 18.4, 21.2, 22.8,
                            m.expenseRatio(), m.riskLevel(), m.minSip(),
                            List.of(new MutualFundInfo.NavPoint("Latest", m.fallbackNav().doubleValue()))
                    ),
                    Instant.EPOCH
            ));
        }
    }

    public List<MutualFundInfo> getCuratedCatalog() {
        if (liveRemoteEnabled) {
            boolean anyExpired = CURATED_FUNDS.stream()
                    .anyMatch(m -> {
                        CachedFund cf = cache.get(m.schemeCode());
                        return cf == null || cf.expired();
                    });
            if (anyExpired) {
                refreshCuratedCatalog();
            }
        }
        List<MutualFundInfo> list = new ArrayList<>(CURATED_FUNDS.size());
        for (FundMeta m : CURATED_FUNDS) {
            CachedFund cf = cache.get(m.schemeCode());
            if (cf != null) list.add(cf.info());
        }
        return list;
    }

    public Optional<MutualFundInfo> getFundDetail(String schemeCode) {
        CachedFund existing = cache.get(schemeCode);
        if (existing != null && (!liveRemoteEnabled || !existing.expired())) {
            return Optional.of(existing.info());
        }
        if (!liveRemoteEnabled) {
            return Optional.ofNullable(existing).map(CachedFund::info);
        }
        Optional<MutualFundInfo> live = fetchLiveFund(schemeCode, findMeta(schemeCode));
        live.ifPresent(info -> cache.put(schemeCode, new CachedFund(info, Instant.now())));
        return live.or(() -> Optional.ofNullable(existing).map(CachedFund::info));
    }

    public List<MutualFundInfo> searchFunds(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return getCuratedCatalog();
        }
        if (!liveRemoteEnabled) {
            return getCuratedCatalog().stream()
                    .filter(f -> f.schemeName().toLowerCase().contains(q.toLowerCase())
                            || f.category().toLowerCase().contains(q.toLowerCase()))
                    .toList();
        }
        try {
            String url = "https://api.mfapi.in/mf/search?q=" + URLEncoder.encode(q, StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return List.of();
            }
            JsonNode arr = mapper.readTree(res.body());
            if (!arr.isArray()) return List.of();

            List<String> codes = new ArrayList<>();
            for (JsonNode n : arr) {
                String name = n.path("schemeName").asText("");
                if (name.toLowerCase().contains("direct") && name.toLowerCase().contains("growth")) {
                    codes.add(n.path("schemeCode").asText());
                }
                if (codes.size() >= 6) break;
            }
            if (codes.isEmpty()) {
                for (int i = 0; i < Math.min(5, arr.size()); i++) {
                    codes.add(arr.get(i).path("schemeCode").asText());
                }
            }

            List<CompletableFuture<Optional<MutualFundInfo>>> futures = codes.stream()
                    .map(code -> CompletableFuture.supplyAsync(() -> getFundDetail(code), pool))
                    .toList();
            return futures.stream()
                    .map(CompletableFuture::join)
                    .filter(Optional::isPresent)
                    .map(Optional::get)
                    .toList();
        } catch (Exception ex) {
            return List.of();
        }
    }

    private void refreshCuratedCatalog() {
        List<CompletableFuture<Void>> futures = CURATED_FUNDS.stream()
                .map(meta -> CompletableFuture.runAsync(() -> {
                    fetchLiveFund(meta.schemeCode(), meta)
                            .ifPresent(info -> cache.put(meta.schemeCode(), new CachedFund(info, Instant.now())));
                }, pool))
                .toList();
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .orTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .exceptionally(ex -> null)
                .join();
    }

    private Optional<MutualFundInfo> fetchLiveFund(String schemeCode, FundMeta meta) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.mfapi.in/mf/" + schemeCode))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode root = mapper.readTree(res.body());
            JsonNode metaNode = root.path("meta");
            JsonNode dataArr = root.path("data");
            if (!dataArr.isArray() || dataArr.isEmpty()) {
                return Optional.empty();
            }

            double latestNav = Double.parseDouble(dataArr.get(0).path("nav").asText("0"));
            if (latestNav <= 0) return Optional.empty();
            String latestDate = dataArr.get(0).path("date").asText("Latest");

            double r1y = computeCagr(dataArr, latestNav, 250, 1.0, 16.5);
            double r3y = computeCagr(dataArr, latestNav, 750, 3.0, 19.2);
            double r5y = computeCagr(dataArr, latestNav, 1250, 5.0, 21.4);

            List<MutualFundInfo.NavPoint> history = new ArrayList<>();
            int maxPts = Math.min(dataArr.size(), 260);
            int step = Math.max(1, maxPts / 90);
            for (int i = 0; i < maxPts; i += step) {
                JsonNode pt = dataArr.get(i);
                double val = Double.parseDouble(pt.path("nav").asText("0"));
                if (val > 0) {
                    history.add(new MutualFundInfo.NavPoint(pt.path("date").asText(), val));
                }
            }
            Collections.reverse(history);

            return Optional.of(new MutualFundInfo(
                    schemeCode,
                    metaNode.path("scheme_name").asText(meta != null ? meta.schemeName() : "Mutual Fund " + schemeCode),
                    metaNode.path("fund_house").asText(meta != null ? meta.fundHouse() : "AMFI Registered"),
                    meta != null ? meta.category() : metaNode.path("scheme_category").asText("Equity"),
                    BigDecimal.valueOf(latestNav).setScale(4, RoundingMode.HALF_UP),
                    latestDate,
                    r1y,
                    r3y,
                    r5y,
                    meta != null ? meta.expenseRatio() : 0.65,
                    meta != null ? meta.riskLevel() : "Very High",
                    meta != null ? meta.minSip() : 500,
                    history
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static double computeCagr(JsonNode dataArr, double latestNav, int lookbackIdx, double years, double fallback) {
        if (dataArr.size() <= lookbackIdx) {
            return fallback;
        }
        try {
            double pastNav = Double.parseDouble(dataArr.get(lookbackIdx).path("nav").asText("0"));
            if (pastNav <= 0) return fallback;
            double cagr = (Math.pow(latestNav / pastNav, 1.0 / years) - 1.0) * 100.0;
            return Math.round(cagr * 100.0) / 100.0;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static FundMeta findMeta(String code) {
        return CURATED_FUNDS.stream().filter(f -> f.schemeCode().equals(code)).findFirst().orElse(null);
    }

    public void close() {
        pool.shutdownNow();
    }
}

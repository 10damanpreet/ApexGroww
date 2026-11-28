package com.apexpulse.market.io;

import com.apexpulse.market.model.MarketIndexQuote;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.StockSearchResult;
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
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Fetches real-world live stock quotes, NSE/BSE indices, historical OHLCV candles,
 * and symbol search suggestions from Yahoo Finance via Java HttpClient.
 */
public class YahooFinanceFeedClient implements MarketDataProvider {
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    @Override
    public String getProviderName() {
        return "Yahoo Finance India/NSE";
    }

    public record LiveChartData(
            String symbol,
            String companyName,
            String sector,
            String currency,
            String exchange,
            BigDecimal currentPrice,
            BigDecimal previousClose,
            BigDecimal dayOpen,
            BigDecimal dayHigh,
            BigDecimal dayLow,
            BigDecimal fiftyTwoWeekHigh,
            BigDecimal fiftyTwoWeekLow,
            long volume,
            Instant updatedAt,
            Instant sessionStart,
            Instant sessionEnd,
            List<PriceTick> ticks
    ) {
    }

    public record RangeInterval(String range, String interval) {
        public static RangeInterval fromUiRange(String uiRange) {
            if (uiRange == null) {
                return new RangeInterval("1d", "5m");
            }
            return switch (uiRange.trim().toUpperCase()) {
                case "1W", "5D" -> new RangeInterval("5d", "15m");
                case "1M", "1MO" -> new RangeInterval("1mo", "1d");
                case "1Y" -> new RangeInterval("1y", "1wk");
                case "5Y", "ALL" -> new RangeInterval("5y", "1mo");
                default -> new RangeInterval("1d", "5m");
            };
        }
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public Optional<LiveChartData> fetchChart(String symbol, String uiRange) {
        RangeInterval ri = RangeInterval.fromUiRange(uiRange);
        return fetchChartRaw(symbol, ri.range(), ri.interval());
    }

    public Optional<LiveChartData> fetchChartRaw(String symbol, String range, String interval) {
        try {
            String encodedSym = URLEncoder.encode(symbol.trim().toUpperCase(), StandardCharsets.UTF_8);
            String url = String.format(
                    "https://query1.finance.yahoo.com/v8/finance/chart/%s?range=%s&interval=%s",
                    encodedSym, range, interval
            );
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return Optional.empty();
            }

            JsonNode root = mapper.readTree(res.body());
            JsonNode resultArr = root.path("chart").path("result");
            if (!resultArr.isArray() || resultArr.isEmpty()) {
                return Optional.empty();
            }
            JsonNode result = resultArr.get(0);
            JsonNode meta = result.path("meta");

            BigDecimal livePrice = decimalOrNull(meta, "regularMarketPrice");
            if (livePrice == null || livePrice.compareTo(BigDecimal.ZERO) <= 0) {
                return Optional.empty();
            }
            BigDecimal prevClose = firstPositive(
                    decimalOrNull(meta, "chartPreviousClose"),
                    decimalOrNull(meta, "previousClose"),
                    livePrice
            );

            List<PriceTick> ticks = parseOhlcTicks(result, livePrice);

            BigDecimal dayOpen = !ticks.isEmpty() ? ticks.get(0).open() : livePrice;
            BigDecimal dayHigh = firstPositive(decimalOrNull(meta, "regularMarketDayHigh"), livePrice);
            BigDecimal dayLow = firstPositive(decimalOrNull(meta, "regularMarketDayLow"), livePrice);
            BigDecimal w52High = firstPositive(decimalOrNull(meta, "fiftyTwoWeekHigh"), dayHigh);
            BigDecimal w52Low = firstPositive(decimalOrNull(meta, "fiftyTwoWeekLow"), dayLow);
            long volume = Math.max(0L, meta.path("regularMarketVolume").asLong(0L));

            long epochSec = meta.path("regularMarketTime").asLong(0L);
            Instant updatedAt = epochSec > 0 ? Instant.ofEpochSecond(epochSec) : Instant.now();
            JsonNode regPeriod = meta.path("currentTradingPeriod").path("regular");
            long sessStartSec = regPeriod.path("start").asLong(0L);
            long sessEndSec = regPeriod.path("end").asLong(0L);
            Instant sessionStart = sessStartSec > 0 ? Instant.ofEpochSecond(sessStartSec) : null;
            Instant sessionEnd = sessEndSec > 0 ? Instant.ofEpochSecond(sessEndSec) : null;

            String companyName = textOrFallback(meta, "longName",
                    textOrFallback(meta, "shortName", symbol.toUpperCase()));
            String currency = textOrFallback(meta, "currency",
                    symbol.endsWith(".NS") || symbol.endsWith(".BO") ? "INR" : "USD");
            String exchange = normalizeExchangeName(textOrFallback(meta, "exchangeName", "NSE"));

            return Optional.of(new LiveChartData(
                    meta.path("symbol").asText(symbol.toUpperCase()).toUpperCase(),
                    companyName,
                    "Equity",
                    currency,
                    exchange,
                    livePrice.setScale(2, RoundingMode.HALF_UP),
                    prevClose.setScale(2, RoundingMode.HALF_UP),
                    dayOpen.setScale(2, RoundingMode.HALF_UP),
                    dayHigh.setScale(2, RoundingMode.HALF_UP),
                    dayLow.setScale(2, RoundingMode.HALF_UP),
                    w52High.setScale(2, RoundingMode.HALF_UP),
                    w52Low.setScale(2, RoundingMode.HALF_UP),
                    volume,
                    updatedAt,
                    sessionStart,
                    sessionEnd,
                    ticks
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    public Optional<MarketIndexQuote> fetchIndexQuote(String symbol, String displayName) {
        return fetchChartRaw(symbol, "1d", "5m").map(data -> {
            BigDecimal change = data.currentPrice().subtract(data.previousClose()).setScale(2, RoundingMode.HALF_UP);
            BigDecimal changePct = data.previousClose().compareTo(BigDecimal.ZERO) > 0
                    ? change.multiply(BigDecimal.valueOf(100)).divide(data.previousClose(), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            return new MarketIndexQuote(
                    data.symbol(),
                    displayName,
                    data.currentPrice(),
                    change,
                    changePct,
                    data.updatedAt()
            );
        });
    }

    public List<StockSearchResult> searchEquities(String query, Set<String> localSymbols) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        try {
            String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
            String url = "https://query1.finance.yahoo.com/v1/finance/search?q="
                    + encoded + "&quotesCount=12&newsCount=0";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return List.of();
            }

            JsonNode quotes = mapper.readTree(res.body()).path("quotes");
            if (!quotes.isArray()) {
                return List.of();
            }

            List<StockSearchResult> results = new ArrayList<>();
            for (JsonNode q : quotes) {
                String quoteType = q.path("quoteType").asText("");
                if (!"EQUITY".equalsIgnoreCase(quoteType)) {
                    continue;
                }
                String sym = q.path("symbol").asText("").trim().toUpperCase();
                if (sym.isEmpty()) {
                    continue;
                }
                String shortName = q.path("shortname").asText(sym);
                String longName = q.path("longname").asText(shortName);
                String exch = normalizeExchangeName(q.path("exchDisp").asText(q.path("exchange").asText("NSE")));
                String sector = q.path("sectorDisp").asText(q.path("sector").asText("Equity"));
                results.add(new StockSearchResult(sym, shortName, longName, exch, sector, localSymbols.contains(sym)));
            }

            // Prioritize Indian exchanges (.NS / .BO) just like Groww
            results.sort(Comparator
                    .comparingInt((StockSearchResult r) -> r.symbol().endsWith(".NS") ? 0 : (r.symbol().endsWith(".BO") ? 1 : 2))
                    .thenComparing(StockSearchResult::symbol));
            return results;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static List<PriceTick> parseOhlcTicks(JsonNode result, BigDecimal fallbackPrice) {
        JsonNode timestamps = result.path("timestamp");
        JsonNode quotes = result.path("indicators").path("quote");
        if (!timestamps.isArray() || !quotes.isArray() || quotes.isEmpty()) {
            return List.of();
        }
        JsonNode q = quotes.get(0);
        JsonNode opens = q.path("open");
        JsonNode highs = q.path("high");
        JsonNode lows = q.path("low");
        JsonNode closes = q.path("close");
        JsonNode vols = q.path("volume");

        List<PriceTick> ticks = new ArrayList<>(timestamps.size());
        BigDecimal lastClose = fallbackPrice;
        for (int i = 0; i < timestamps.size(); i++) {
            JsonNode closeNode = closes.get(i);
            if (closeNode == null || closeNode.isNull()) {
                continue;
            }
            BigDecimal close = BigDecimal.valueOf(closeNode.asDouble()).setScale(2, RoundingMode.HALF_UP);
            if (close.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            BigDecimal open = (opens.get(i) != null && !opens.get(i).isNull())
                    ? BigDecimal.valueOf(opens.get(i).asDouble()).setScale(2, RoundingMode.HALF_UP) : lastClose;
            BigDecimal high = (highs.get(i) != null && !highs.get(i).isNull())
                    ? BigDecimal.valueOf(highs.get(i).asDouble()).setScale(2, RoundingMode.HALF_UP) : open.max(close);
            BigDecimal low = (lows.get(i) != null && !lows.get(i).isNull())
                    ? BigDecimal.valueOf(lows.get(i).asDouble()).setScale(2, RoundingMode.HALF_UP) : open.min(close);
            long vol = (vols.get(i) != null && !vols.get(i).isNull()) ? Math.max(0L, vols.get(i).asLong(0L)) : 0L;
            Instant ts = Instant.ofEpochSecond(timestamps.get(i).asLong());
            ticks.add(new PriceTick(ts, open, high, low, close, vol));
            lastClose = close;
        }
        return ticks;
    }

    private static BigDecimal decimalOrNull(JsonNode node, String field) {
        JsonNode n = node.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        double val = n.asDouble(Double.NaN);
        if (Double.isNaN(val) || Double.isInfinite(val) || val <= 0) {
            return null;
        }
        return BigDecimal.valueOf(val);
    }

    private static BigDecimal firstPositive(BigDecimal... candidates) {
        for (BigDecimal c : candidates) {
            if (c != null && c.compareTo(BigDecimal.ZERO) > 0) {
                return c;
            }
        }
        return BigDecimal.ONE;
    }

    private static String textOrFallback(JsonNode node, String field, String fallback) {
        JsonNode n = node.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return fallback;
        }
        String text = n.asText("").trim();
        return text.isEmpty() ? fallback : text;
    }

    private static String normalizeExchangeName(String raw) {
        if (raw == null) return "NSE";
        return switch (raw.trim().toUpperCase()) {
            case "NSI", "NSE" -> "NSE";
            case "BOM", "BSE" -> "BSE";
            case "NMS", "NGM", "NAS", "NASDAQ" -> "NASDAQ";
            case "NYQ", "NYSE" -> "NYSE";
            default -> raw.trim().toUpperCase();
        };
    }
}

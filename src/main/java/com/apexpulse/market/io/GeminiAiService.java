package com.apexpulse.market.io;

import com.apexpulse.market.model.CompanyNewsItem;
import com.apexpulse.market.model.MutualFundHolding;
import com.apexpulse.market.model.MutualFundInfo;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.TechnicalIndicators;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Integrates Google Gemini API (gemini-2.5-flash) for AI stock research, economic results/events
 * summaries, and portfolio health diagnostics. Never hardcodes keys; loads from env or gitignored .env.
 */
public class GeminiAiService {
    public record StockAiInsights(
            boolean aiPowered,
            String modelUsed,
            String summary,
            String economicResults,
            String corporateEvents,
            String technicalOutlook,
            String keyRisks,
            Instant generatedAt
    ) {
    }

    public record PortfolioAiInsights(
            boolean aiPowered,
            String modelUsed,
            String healthRating,
            String summary,
            String diversificationNotes,
            String actionSteps,
            Instant generatedAt
    ) {
    }

    public record MfAiInsights(
            boolean aiPowered,
            String modelUsed,
            String verdict,
            String summary,
            String sipSuitability,
            String riskAndExpenseNote,
            Instant generatedAt
    ) {
    }

    public record CopilotAnswer(
            boolean aiPowered,
            String modelUsed,
            String headline,
            String answer,
            List<String> keyBullets,
            Instant generatedAt
    ) {
    }

    private record CachedStockAi(StockAiInsights value, Instant at) {
        boolean expired() {
            return Instant.now().isAfter(at.plusSeconds(300));
        }
    }

    private record GeminiCallResult(String modelUsed, String jsonText) {
    }

    private static final List<String> GEMINI_MODELS = List.of(
            "gemini-3-flash-preview",
            "gemini-2.5-flash-lite",
            "gemini-flash-latest",
            "gemini-flash-lite-latest"
    );

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Path envFile;
    private final ConcurrentHashMap<String, CachedStockAi> stockAiCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedCopilot> copilotCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, java.util.Deque<Instant>> userRateWindows = new ConcurrentHashMap<>();
    private volatile int rateLimitPerMinute = 12;
    private volatile String overrideApiKey;
    private volatile String lastWorkingModelLabel = "Gemini 3 Flash";

    public static final String EDUCATIONAL_DISCLAIMER =
            "Educational AI summary for paper trading only — not SEBI-registered investment advice.";

    private record CachedCopilot(CopilotAnswer value, Instant at) {
        boolean expired() {
            return Instant.now().isAfter(at.plusSeconds(120));
        }
    }

    public GeminiAiService(Path projectRoot) {
        this.envFile = projectRoot.resolve(".env");
    }

    public void setRateLimitPerMinute(int limit) {
        this.rateLimitPerMinute = Math.max(2, Math.min(limit, 120));
    }

    public int getRateLimitPerMinute() {
        return rateLimitPerMinute;
    }

    private boolean allowUserAiCall(long userId) {
        long key = Math.max(0L, userId);
        java.util.Deque<Instant> window = userRateWindows.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
        Instant cutoff = Instant.now().minusSeconds(60);
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
                window.pollFirst();
            }
            if (window.size() >= rateLimitPerMinute) {
                return false;
            }
            window.addLast(Instant.now());
            return true;
        }
    }

    public boolean isConfigured() {
        String key = resolveApiKey();
        return key != null && !key.isBlank();
    }

    public String getActiveModelLabel() {
        return lastWorkingModelLabel;
    }

    public void setRuntimeApiKey(String apiKey) {
        this.overrideApiKey = apiKey != null ? apiKey.trim() : null;
        stockAiCache.clear();
    }

    private String resolveApiKey() {
        if (overrideApiKey != null && !overrideApiKey.isBlank()) {
            return overrideApiKey;
        }
        String env = System.getenv("GEMINI_API_KEY");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        String prop = System.getProperty("GEMINI_API_KEY");
        if (prop != null && !prop.isBlank()) {
            return prop.trim();
        }
        List<Path> candidates = new ArrayList<>();
        candidates.add(envFile);
        candidates.add(Path.of("").toAbsolutePath().resolve(".env"));
        candidates.add(Path.of("").toAbsolutePath().resolve("..").resolve(".env").normalize());
        try {
            var cs = GeminiAiService.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                Path codePath = Path.of(cs.getLocation().toURI()).toAbsolutePath();
                if (codePath.getParent() != null) {
                    candidates.add(codePath.getParent().resolve(".env"));
                    if (codePath.getParent().getParent() != null) {
                        candidates.add(codePath.getParent().getParent().resolve(".env"));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        for (Path p : candidates) {
            try {
                if (p != null && Files.isRegularFile(p)) {
                    for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                        String trimmed = line.trim();
                        if (trimmed.startsWith("GEMINI_API_KEY=")) {
                            String val = trimmed.substring("GEMINI_API_KEY=".length()).trim();
                            if (!val.isEmpty()) return val;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public StockAiInsights analyzeStock(
            StockSnapshot stock,
            TechnicalIndicators tech,
            List<CompanyNewsItem> news
    ) {
        return analyzeStock(stock, tech, news, 0L);
    }

    public StockAiInsights analyzeStock(
            StockSnapshot stock,
            TechnicalIndicators tech,
            List<CompanyNewsItem> news,
            long userId
    ) {
        CachedStockAi cached = stockAiCache.get(stock.symbol());
        if (cached != null && !cached.expired()) {
            return cached.value();
        }
        if (userId > 0 && !allowUserAiCall(userId)) {
            return fallbackStockInsights(stock, tech, news,
                    "Per-user AI rate limit (" + rateLimitPerMinute + "/min) reached");
        }

        String apiKey = resolveApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return fallbackStockInsights(stock, tech, news, "Gemini API key not configured");
        }

        String newsContext = news.stream()
                .limit(5)
                .map(n -> "- " + n.title() + " (" + n.source() + ", " + n.publishedAt() + ")")
                .collect(Collectors.joining("\n"));
        if (newsContext.isEmpty()) {
            newsContext = "No recent RSS headlines returned.";
        }

        String prompt = String.format("""
                You are an educational financial data summarizer inside a paper-trading simulator.
                DO NOT give buy/sell advice or price targets. Provide strictly objective educational commentary for %s (%s, Exchange: %s, Sector: %s).
                Current Price: %s %s (1D change: %s%%), Day Range: %s-%s, 52W Range: %s-%s.
                Technical Rating: %s (Bullish: %d, Bearish: %d), RSI(14): %.2f (%s), MACD: %.2f (%s), Pivot Support S1: %s, Resistance R1: %s.
                Recent Headlines:
                %s

                Respond strictly in compact valid JSON with exact keys:
                {
                  "summary": "2 concise educational sentences on company & current market positioning",
                  "economicResults": "2 concise sentences summarizing recent financial performance / revenue & profit drivers (or macro outlook if an index)",
                  "corporateEvents": "2 concise sentences covering key corporate events, dividends, earnings season, or index catalysts",
                  "technicalOutlook": "1-2 sentences interpreting the %s technical setup, RSI & key support/resistance objectively",
                  "keyRisks": "1-2 sentences on valuation, sector, or macro risks. End with: Not financial advice."
                }
                """,
                stock.companyName(), stock.symbol(), stock.exchange(), stock.sector(),
                stock.currentPrice(), stock.currency(), stock.changePercent(),
                stock.dayLow(), stock.dayHigh(), stock.fiftyTwoWeekLow(), stock.fiftyTwoWeekHigh(),
                tech.rating(), tech.bullishCount(), tech.bearishCount(),
                tech.rsi14(), tech.rsiSignal(), tech.macd(), tech.macdSignal(),
                tech.support1(), tech.resistance1(),
                newsContext,
                tech.rating()
        );

        try {
            GeminiCallResult callResult = callGeminiJson(apiKey, prompt);
            JsonNode node = parseLenientJson(callResult.jsonText());
            StockAiInsights insights = new StockAiInsights(
                    true,
                    callResult.modelUsed(),
                    textOr(node, "summary", stock.companyName() + " analysis complete."),
                    textOr(node, "economicResults", "Review quarterly revenue and margin trends in latest filings."),
                    textOr(node, "corporateEvents", "Monitor upcoming quarterly earnings and board announcements."),
                    textOr(node, "technicalOutlook", "Technical stance is " + tech.rating() + "."),
                    textOr(node, "keyRisks", "Monitor sector volatility and global macro cues."),
                    Instant.now()
            );
            stockAiCache.put(stock.symbol(), new CachedStockAi(insights, Instant.now()));
            return insights;
        } catch (Exception ex) {
            return fallbackStockInsights(stock, tech, news, ex.getMessage());
        }
    }

    public PortfolioAiInsights analyzePortfolio(PortfolioSummary summary, List<MutualFundHolding> mfHoldings) {
        String apiKey = resolveApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return fallbackPortfolioInsights(summary, mfHoldings);
        }

        String eqSummary = summary.positions().stream()
                .map(p -> String.format("%s (%s): %d sh, Value INR %s, P&L %s%%",
                        p.symbol(), p.sector(), p.quantity(), p.marketValue(), p.unrealizedPnlPercent()))
                .collect(Collectors.joining("; "));
        String mfSummary = mfHoldings.stream()
                .map(m -> String.format("%s (%s): Value INR %s, Returns %s%%",
                        m.schemeName(), m.category(), m.currentValue(), m.returnsPercent()))
                .collect(Collectors.joining("; "));

        String prompt = String.format("""
                You are a SEBI-style educational wealth coach inside a Groww-like portfolio app.
                Cash Balance: INR %s | Equity Value: INR %s | Equity Unrealized P&L: INR %s (%s%%) | Realized P&L: INR %s.
                Stock Holdings: %s
                Mutual Fund Holdings: %s

                Respond strictly in compact valid JSON with exact keys:
                {
                  "healthRating": "Strong" or "Balanced" or "Concentrated" or "Needs Diversification",
                  "summary": "2 concise sentences reviewing overall portfolio performance and cash vs equity split",
                  "diversificationNotes": "2 concise sentences assessing sector/asset-class concentration across stocks and mutual funds",
                  "actionSteps": "2 concise practical educational suggestions (e.g. SIP allocation, rebalancing, or stop-loss discipline)"
                }
                """,
                summary.cashBalance(), summary.investedValue(), summary.totalUnrealizedPnl(),
                summary.totalUnrealizedPnlPercent(), summary.totalRealizedPnl(),
                eqSummary.isEmpty() ? "None" : eqSummary,
                mfSummary.isEmpty() ? "None" : mfSummary
        );

        try {
            GeminiCallResult callResult = callGeminiJson(apiKey, prompt);
            JsonNode node = parseLenientJson(callResult.jsonText());
            return new PortfolioAiInsights(
                    true,
                    callResult.modelUsed(),
                    textOr(node, "healthRating", "Balanced"),
                    textOr(node, "summary", "Portfolio review complete."),
                    textOr(node, "diversificationNotes", "Consider balancing large-cap, flexi-cap mutual funds, and cash."),
                    textOr(node, "actionSteps", "Maintain disciplined SIPs and GTT stop-losses."),
                    Instant.now()
            );
        } catch (Exception ex) {
            return fallbackPortfolioInsights(summary, mfHoldings);
        }
    }

    private GeminiCallResult callGeminiJson(String apiKey, String promptText) throws Exception {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode contents = root.putArray("contents");
        ObjectNode msg = contents.addObject();
        ArrayNode parts = msg.putArray("parts");
        parts.addObject().put("text", promptText);

        ObjectNode genConfig = root.putObject("generationConfig");
        genConfig.put("temperature", 0.35);
        genConfig.put("responseMimeType", "application/json");
        String payload = mapper.writeValueAsString(root);

        Exception lastError = null;
        for (String modelId : GEMINI_MODELS) {
            try {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/" + modelId + ":generateContent";
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .header("x-goog-api-key", apiKey)
                        .timeout(Duration.ofSeconds(20))
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() != 200) {
                    lastError = new IllegalStateException("HTTP " + res.statusCode() + " on " + modelId);
                    continue;
                }

                JsonNode tree = mapper.readTree(res.body());
                JsonNode resParts = tree.path("candidates").path(0).path("content").path("parts");
                String extracted = null;
                if (resParts.isArray()) {
                    for (JsonNode part : resParts) {
                        if (!part.path("thought").asBoolean(false)) {
                            String txt = part.path("text").asText("");
                            if (!txt.isBlank()) {
                                extracted = txt;
                            }
                        }
                    }
                }
                if (extracted == null || extracted.isBlank()) {
                    lastError = new IllegalStateException("Gemini returned empty response on " + modelId);
                    continue;
                }
                String label = formatModelName(modelId);
                this.lastWorkingModelLabel = label;
                return new GeminiCallResult(label, extracted);
            } catch (Exception ex) {
                lastError = ex;
            }
        }
        throw lastError != null ? lastError : new IllegalStateException("All Gemini models unavailable");
    }

    public MfAiInsights analyzeMutualFund(MutualFundInfo fund) {
        String apiKey = resolveApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return fallbackMfInsights(fund);
        }
        String prompt = String.format("""
                You are an Indian mutual fund advisor on Groww.
                Analyze %s (Fund House: %s, Category: %s).
                Current NAV: INR %s (%s). Returns CAGR: 1Y=%.2f%%, 3Y=%.2f%%, 5Y=%.2f%%.
                Expense Ratio: %.2f%% | Risk Level: %s | Min SIP: INR %d.

                Respond strictly in compact valid JSON:
                {
                  "verdict": "Strong SIP Core" or "Wealth Compounder" or "Index Core" or "High-Risk Growth",
                  "summary": "2 concise sentences evaluating performance consistency and benchmark positioning",
                  "sipSuitability": "2 concise sentences on ideal investment horizon (e.g. 3-7+ years), SIP vs lumpsum fit, and allocation",
                  "riskAndExpenseNote": "1-2 concise sentences commenting on expense ratio %.2f%% and drawdown volatility"
                }
                """,
                fund.schemeName(), fund.fundHouse(), fund.category(),
                fund.nav(), fund.navDate(), fund.return1Y(), fund.return3Y(), fund.return5Y(),
                fund.expenseRatio(), fund.riskLevel(), fund.minSipAmount(), fund.expenseRatio()
        );
        try {
            GeminiCallResult callResult = callGeminiJson(apiKey, prompt);
            JsonNode node = parseLenientJson(callResult.jsonText());
            return new MfAiInsights(
                    true,
                    callResult.modelUsed(),
                    textOr(node, "verdict", "Long-Term SIP Fit"),
                    textOr(node, "summary", fund.schemeName() + " demonstrates consistent Direct Plan growth."),
                    textOr(node, "sipSuitability", "Best suited for 5+ year monthly SIP compounding."),
                    textOr(node, "riskAndExpenseNote", "Monitor market-cycle volatility and keep expense ratio in check."),
                    Instant.now()
            );
        } catch (Exception ex) {
            return fallbackMfInsights(fund);
        }
    }

    public CopilotAnswer askCopilot(
            String question,
            StockSnapshot stock,
            TechnicalIndicators tech,
            PortfolioSummary summary,
            List<MutualFundHolding> mfHoldings,
            List<CompanyNewsItem> news
    ) {
        return askCopilot(question, stock, tech, summary, mfHoldings, news, 0L);
    }

    public CopilotAnswer askCopilot(
            String question,
            StockSnapshot stock,
            TechnicalIndicators tech,
            PortfolioSummary summary,
            List<MutualFundHolding> mfHoldings,
            List<CompanyNewsItem> news,
            long userId
    ) {
        String apiKey = resolveApiKey();
        String cleanQ = (question == null || question.isBlank())
                ? "Summarize the selected stock, technical outlook, and my overall portfolio strategy."
                : question.trim();
        String cacheKey = userId + "::" + (stock != null ? stock.symbol() : "PORT") + "::" + cleanQ.toLowerCase();
        CachedCopilot cached = copilotCache.get(cacheKey);
        if (cached != null && !cached.expired()) {
            return cached.value();
        }
        if (apiKey == null || apiKey.isBlank() || (userId > 0 && !allowUserAiCall(userId))) {
            return fallbackCopilot(cleanQ, stock, tech, summary, mfHoldings);
        }

        String stockCtx = stock != null
                ? String.format("%s (%s, %s): Price %s %s (1D %s%%), Tech Rating=%s, RSI=%.1f, S1=%s, R1=%s",
                        stock.companyName(), stock.symbol(), stock.exchange(), stock.currentPrice(), stock.currency(),
                        stock.changePercent(), tech != null ? tech.rating() : "N/A",
                        tech != null ? tech.rsi14() : 50.0,
                        tech != null ? tech.support1() : "N/A", tech != null ? tech.resistance1() : "N/A")
                : "None selected";
        String holdingsCtx = summary != null && !summary.positions().isEmpty()
                ? summary.positions().stream()
                    .map(p -> p.symbol() + ":" + p.quantity() + "sh (P&L " + p.unrealizedPnlPercent() + "%)")
                    .collect(Collectors.joining(", "))
                : "No stocks held";
        String mfCtx = mfHoldings != null && !mfHoldings.isEmpty()
                ? mfHoldings.stream().map(m -> m.schemeName() + " (INR " + m.currentValue() + ")")
                    .collect(Collectors.joining(", "))
                : "No mutual funds";
        String newsCtx = news != null && !news.isEmpty()
                ? news.stream().limit(3).map(CompanyNewsItem::title).collect(Collectors.joining(" | "))
                : "None";

        String prompt = String.format("""
                You are Apex AI, a real-time Indian equity, mutual fund & wealth analyst inside Groww-like ApexGroww.
                User Question: %s
                Selected Asset: %s
                Latest News: %s
                Demat Cash: INR %s | Equity Value: INR %s | Stock Holdings: %s | Mutual Funds: %s

                Respond strictly in compact valid JSON:
                {
                  "headline": "Short 5-8 word headline answering the question",
                  "answer": "Clear, insightful 3-4 sentence educational analysis referencing live numbers above",
                  "keyBullets": ["Actionable takeaway 1", "Risk/level to watch 2", "Portfolio/SIP tip 3"]
                }
                """,
                cleanQ, stockCtx, newsCtx,
                summary != null ? summary.cashBalance() : "0",
                summary != null ? summary.investedValue() : "0",
                holdingsCtx, mfCtx
        );

        try {
            GeminiCallResult callResult = callGeminiJson(apiKey, prompt);
            JsonNode node = parseLenientJson(callResult.jsonText());
            List<String> bullets = new java.util.ArrayList<>();
            JsonNode arr = node.path("keyBullets");
            if (arr.isArray()) {
                for (JsonNode b : arr) {
                    if (!b.asText().isBlank()) bullets.add(b.asText().trim());
                }
            }
            if (bullets.isEmpty()) {
                bullets = List.of(
                        "Review key support/resistance and 20-day moving average before placing orders.",
                        "Use GTT / Stop-Loss orders to protect downside.",
                        "Balance direct equities with Index or Flexi-Cap SIPs."
                );
            }
            CopilotAnswer ans = new CopilotAnswer(
                    true,
                    callResult.modelUsed(),
                    textOr(node, "headline", "Apex AI Market & Wealth Brief"),
                    textOr(node, "answer", "Analysis complete based on live market and Demat portfolio data."),
                    bullets,
                    Instant.now()
            );
            copilotCache.put(cacheKey, new CachedCopilot(ans, Instant.now()));
            return ans;
        } catch (Exception ex) {
            return fallbackCopilot(cleanQ, stock, tech, summary, mfHoldings);
        }
    }

    private static MfAiInsights fallbackMfInsights(MutualFundInfo fund) {
        return new MfAiInsights(
                false,
                "Fund Heuristic",
                fund.return3Y() >= 15.0 ? "Strong Wealth Compounder" : "Balanced Core Fund",
                String.format("%s delivers %.2f%% (1Y) and %.2f%% (3Y) Direct Plan returns in %s.",
                        fund.schemeName(), fund.return1Y(), fund.return3Y(), fund.category()),
                String.format("Suitable for disciplined monthly SIPs (from INR %d/mo) over a 3–7 year horizon.",
                        fund.minSipAmount()),
                String.format("Direct expense ratio is %.2f%% (%s risk category).", fund.expenseRatio(), fund.riskLevel()),
                Instant.now()
        );
    }

    private static CopilotAnswer fallbackCopilot(
            String q, StockSnapshot stock, TechnicalIndicators tech,
            PortfolioSummary summary, List<MutualFundHolding> mfHoldings) {
        String symInfo = stock != null
                ? stock.companyName() + " at " + stock.currentPrice() + " " + stock.currency()
                + (tech != null ? " (" + tech.rating() + ", RSI " + String.format("%.1f", tech.rsi14()) + ")" : "")
                : "your watchlist";
        return new CopilotAnswer(
                false,
                "Quantitative Assistant",
                "Insights for " + (stock != null ? stock.companyName() : "Your Portfolio"),
                "Reviewing live data for " + symInfo + ". Cash balance is INR "
                        + (summary != null ? summary.cashBalance() : "0")
                        + " with " + (summary != null ? summary.positions().size() : 0) + " equity positions and "
                        + (mfHoldings != null ? mfHoldings.size() : 0) + " mutual fund schemes.",
                List.of(
                        stock != null && tech != null
                                ? "Pivot S1: " + tech.support1() + " | Resistance R1: " + tech.resistance1()
                                : "Use 1W–5Y timeframes to judge medium/long-term trend.",
                        "Deploy systematic Monthly SIPs in Direct Index/Flexi-Cap funds for core compounding.",
                        "Set GTT Stop-Loss levels to manage downside volatility."
                ),
                Instant.now()
        );
    }

    private static String formatModelName(String modelId) {
        return switch (modelId) {
            case "gemini-3-flash-preview" -> "Gemini 3 Flash";
            case "gemini-2.5-flash-lite" -> "Gemini 2.5 Flash-Lite";
            case "gemini-flash-latest" -> "Gemini Flash";
            case "gemini-flash-lite-latest" -> "Gemini Flash-Lite";
            default -> modelId;
        };
    }

    private JsonNode parseLenientJson(String raw) throws Exception {
        String clean = raw.trim();
        if (clean.startsWith("```")) {
            clean = clean.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "").trim();
        }
        return mapper.readTree(clean);
    }

    private static StockAiInsights fallbackStockInsights(
            StockSnapshot stock, TechnicalIndicators tech, List<CompanyNewsItem> news, String note) {
        String latestHeadline = news.isEmpty() ? "No recent headlines cached." : news.get(0).title();
        return new StockAiInsights(
                false,
                "Quantitative Fallback (" + note + ")",
                String.format("%s (%s) trades at %s %s (%s%% today) within a 52W range of %s–%s.",
                        stock.companyName(), stock.symbol(), stock.currentPrice(), stock.currency(),
                        stock.changePercent(), stock.fiftyTwoWeekLow(), stock.fiftyTwoWeekHigh()),
                "Check latest news feed below: " + latestHeadline,
                "Track upcoming quarterly results, dividend record dates, and NSE corporate announcements.",
                String.format("Technical indicator summary is %s (%d Bullish / %d Bearish), RSI %.1f, Pivot S1 %s / R1 %s.",
                        tech.rating(), tech.bullishCount(), tech.bearishCount(), tech.rsi14(),
                        tech.support1(), tech.resistance1()),
                "Manage position sizing and use GTT / Stop-Loss orders to limit downside.",
                Instant.now()
        );
    }

    private static PortfolioAiInsights fallbackPortfolioInsights(
            PortfolioSummary summary, List<MutualFundHolding> mfHoldings) {
        return new PortfolioAiInsights(
                false,
                "Portfolio Heuristic",
                summary.positions().size() >= 4 || !mfHoldings.isEmpty() ? "Balanced" : "Concentrated",
                String.format("Invested Equity: INR %s, Mutual Funds: %d scheme(s), Wallet Cash: INR %s.",
                        summary.investedValue(), mfHoldings.size(), summary.cashBalance()),
                "Combining bluechip stocks with diversified index/flexi-cap mutual funds helps reduce single-stock risk.",
                "Use monthly SIPs for disciplined rupee-cost averaging and set GTT stop-losses on concentrated holdings.",
                Instant.now()
        );
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        JsonNode n = node.path(field);
        return (!n.isMissingNode() && !n.asText().isBlank()) ? n.asText().trim() : fallback;
    }
}

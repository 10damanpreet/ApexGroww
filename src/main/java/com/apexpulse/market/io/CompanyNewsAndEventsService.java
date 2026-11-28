package com.apexpulse.market.io;

import com.apexpulse.market.model.CompanyNewsItem;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fetches real-world company financial news, earnings updates, and corporate event headlines
 * via Google News India RSS using JDK HttpClient and DOM XML parser.
 */
public class CompanyNewsAndEventsService {
    private record CachedNews(List<CompanyNewsItem> items, Instant fetchedAt) {
        boolean expired() {
            return Instant.now().isAfter(fetchedAt.plusSeconds(180));
        }
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final ConcurrentHashMap<String, CachedNews> cache = new ConcurrentHashMap<>();

    public List<CompanyNewsItem> fetchNewsForCompany(String symbol, String companyName) {
        String key = symbol.toUpperCase();
        CachedNews existing = cache.get(key);
        if (existing != null && !existing.expired()) {
            return existing.items();
        }

        String searchTerms = buildQuery(symbol, companyName);
        List<CompanyNewsItem> items = fetchGoogleNewsRss(searchTerms);
        if (items.isEmpty()) {
            items = fetchYahooFinanceRss(symbol);
        }
        if (!items.isEmpty()) {
            cache.put(key, new CachedNews(items, Instant.now()));
        }
        return items;
    }

    private static String buildQuery(String symbol, String companyName) {
        if ("^NSEI".equals(symbol)) return "NIFTY 50 NSE market India";
        if ("^BSESN".equals(symbol)) return "BSE SENSEX India stock market";
        if ("^NSEBANK".equals(symbol)) return "Bank Nifty NSE India";
        String cleanCompany = companyName != null && !companyName.isBlank()
                ? companyName.replace("Limited", "").replace("Ltd.", "").replaceAll("\\s+", " ").trim()
                : symbol.replace(".NS", "").replace(".BO", "");
        return cleanCompany + " stock quarterly results NSE";
    }

    private List<CompanyNewsItem> fetchGoogleNewsRss(String query) {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String url = "https://news.google.com/rss/search?q=" + encoded + "&hl=en-IN&gl=IN&ceid=IN:en";
        return fetchRssFeed(url, "Google News");
    }

    private List<CompanyNewsItem> fetchYahooFinanceRss(String symbol) {
        String encoded = URLEncoder.encode(symbol, StandardCharsets.UTF_8);
        String url = "https://feeds.finance.yahoo.com/rss/2.0/headline?s=" + encoded + "&region=IN&lang=en-IN";
        return fetchRssFeed(url, "Yahoo Finance");
    }

    private List<CompanyNewsItem> fetchRssFeed(String url, String defaultSource) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Accept", "application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
                    .timeout(Duration.ofSeconds(12))
                    .GET()
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return List.of();
            }

            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(res.body().getBytes(StandardCharsets.UTF_8)));

            NodeList nodes = doc.getElementsByTagName("item");
            List<CompanyNewsItem> results = new ArrayList<>();
            int max = Math.min(nodes.getLength(), 8);
            for (int i = 0; i < max; i++) {
                Element el = (Element) nodes.item(i);
                String title = tagText(el, "title");
                String link = tagText(el, "link");
                String pubDate = tagText(el, "pubDate");
                String source = tagText(el, "source");
                if (source.isBlank() && title.contains(" - ")) {
                    int idx = title.lastIndexOf(" - ");
                    source = title.substring(idx + 3).trim();
                    title = title.substring(0, idx).trim();
                }
                if (!title.isBlank()) {
                    results.add(new CompanyNewsItem(title, source.isBlank() ? defaultSource : source, pubDate, link));
                }
            }
            return results;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static String tagText(Element parent, String tag) {
        NodeList list = parent.getElementsByTagName(tag);
        if (list.getLength() == 0 || list.item(0) == null) {
            return "";
        }
        return list.item(0).getTextContent().trim();
    }
}

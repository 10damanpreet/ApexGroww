package com.apexpulse.market;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.engine.ConcurrencyStressService;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.web.ApiServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ApiServerIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void restApiExecutesOrdersInvestmentChartPdfExcelAndStressTestOverHttp() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:api_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {
                ConcurrencyStressService stressService = new ConcurrencyStressService(trading, market);
                try (ApiServer server = new ApiServer(0, db, market, trading, stressService, fileService)) {
                    server.start();
                    String base = "http://localhost:" + server.getPort();
                    HttpClient client = HttpClient.newHttpClient();

                    HttpResponse<String> health = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/health")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, health.statusCode());
                    assertTrue(health.body().contains("\"status\":\"UP\""));

                    // Compulsory Demat account creation via API
                    HttpResponse<String> registerResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/users"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"username\":\"daman\",\"displayName\":\"Daman\",\"panNumber\":\"ABCDE1234F\",\"phone\":\"9876543210\",\"password\":\"Apex@4321\",\"initialCash\":100000}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(201, registerResp.statusCode());
                    assertTrue(registerResp.body().contains("\"dematId\":\"12081600"));
                    assertTrue(registerResp.body().contains("\"panNumber\":\"ABCDE****F\""));

                    // Place valid BUY order for RELIANCE.NS
                    HttpResponse<String> buyResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"symbol\":\"RELIANCE.NS\",\"side\":\"BUY\",\"orderType\":\"MARKET\",\"quantity\":2}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(201, buyResp.statusCode());
                    assertTrue(buyResp.body().contains("\"status\":\"FILLED\""));

                    // Trigger InsufficientFundsException -> 400 INSUFFICIENT_FUNDS
                    HttpResponse<String> badBuy = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"symbol\":\"RELIANCE.NS\",\"side\":\"BUY\",\"orderType\":\"MARKET\",\"quantity\":50000}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(400, badBuy.statusCode());
                    assertTrue(badBuy.body().contains("INSUFFICIENT_FUNDS"));

                    // Investment chart endpoint
                    HttpResponse<String> chartResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/portfolio/1/chart?range=1M")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, chartResp.statusCode());
                    assertTrue(chartResp.body().contains("\"investedValue\""));

                    // Concurrent stress test
                    HttpResponse<String> stressResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/concurrency/stress-test"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"threadCount\":8,\"ordersPerThread\":6}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, stressResp.statusCode());
                    assertTrue(stressResp.body().contains("\"integrityVerified\":true"));

                    // Download PDF statement
                    HttpResponse<byte[]> pdfResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/files/statement?userId=1&format=pdf&period=year&year=2026")).GET().build(),
                            HttpResponse.BodyHandlers.ofByteArray()
                    );
                    assertEquals(200, pdfResp.statusCode());
                    assertEquals("%PDF-", new String(pdfResp.body(), 0, 5, StandardCharsets.US_ASCII));

                    // Download Excel (.xlsx) statement
                    HttpResponse<byte[]> xlsxResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/files/statement?userId=1&format=xlsx&period=month&year=2026&month=11")).GET().build(),
                            HttpResponse.BodyHandlers.ofByteArray()
                    );
                    assertEquals(200, xlsxResp.statusCode());
                    assertEquals("PK", new String(xlsxResp.body(), 0, 2, StandardCharsets.US_ASCII));

                    // Clickable Index chart lookup (^BSESN) + block direct index trading
                    HttpResponse<String> sensexResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/market/stocks/%5EBSESN?range=1M")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, sensexResp.statusCode());
                    assertTrue(sensexResp.body().contains("\"symbol\":\"^BSESN\""));

                    HttpResponse<String> sensexBuy = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/orders"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"symbol\":\"^BSESN\",\"side\":\"BUY\",\"orderType\":\"MARKET\",\"quantity\":1}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(400, sensexBuy.statusCode());

                    // Technicals & Stock Insights endpoint (offline ai=false keeps test deterministic)
                    HttpResponse<String> insightsResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/market/insights/RELIANCE.NS?ai=false")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, insightsResp.statusCode());
                    assertTrue(insightsResp.body().contains("\"movingAverages\""));
                    assertTrue(insightsResp.body().contains("\"support1\""));

                    // Custom Watchlist endpoints
                    HttpResponse<String> wlCreate = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/watchlists"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":1,\"name\":\"Bluechips\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(201, wlCreate.statusCode());
                    assertTrue(wlCreate.body().contains("\"name\":\"Bluechips\""));

                    // Mutual Funds catalog, lumpsum, SIP & AI portfolio status endpoints
                    HttpResponse<String> mfCatalog = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/mf/catalog")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, mfCatalog.statusCode());
                    assertTrue(mfCatalog.body().contains("122639"));

                    // Top up wallet after concurrent stress test before Mutual Fund / SIP purchases
                    HttpResponse<String> depositResp = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/users/1/deposit"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":50000}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, depositResp.statusCode());

                    HttpResponse<String> mfInvest = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/mf/invest"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":1,\"schemeCode\":\"122639\",\"amount\":2500}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(201, mfInvest.statusCode());
                    assertTrue(mfInvest.body().contains("\"schemeCode\":\"122639\""));

                    HttpResponse<String> mfSip = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/mf/sip"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"schemeCode\":\"120716\",\"monthlyAmount\":1000,\"sipDay\":5,\"executeFirstNow\":true}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(201, mfSip.statusCode());
                    assertTrue(mfSip.body().contains("\"installmentsPaid\":1"));

                    HttpResponse<String> aiPortfolio = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/ai/portfolio/1")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, aiPortfolio.statusCode());
                    assertTrue(aiPortfolio.body().contains("\"healthRating\""));
                    assertTrue(aiPortfolio.body().contains("\"summary\""));

                    HttpResponse<String> aiStatus = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/ai/status")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, aiStatus.statusCode());
                    assertTrue(aiStatus.body().contains("\"activeModel\""));

                    HttpResponse<String> aiMf = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/ai/mf/122639")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, aiMf.statusCode());
                    assertTrue(aiMf.body().contains("\"verdict\""));

                    HttpResponse<String> aiAsk = client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/ai/ask"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"userId\":1,\"symbol\":\"RELIANCE.NS\",\"question\":\"Summarize Reliance technicals\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()
                    );
                    assertEquals(200, aiAsk.statusCode());
                    assertTrue(aiAsk.body().contains("\"headline\""));
                    assertTrue(aiAsk.body().contains("\"keyBullets\""));
                }
            }
        }
    }
}

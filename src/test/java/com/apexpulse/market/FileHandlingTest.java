package com.apexpulse.market;

import com.apexpulse.market.db.DatabaseManager;
import com.apexpulse.market.db.PortfolioDao;
import com.apexpulse.market.db.StockDao;
import com.apexpulse.market.db.TransactionDao;
import com.apexpulse.market.db.UserDao;
import com.apexpulse.market.engine.MarketSimulatorEngine;
import com.apexpulse.market.engine.TradingService;
import com.apexpulse.market.exception.FileStorageException;
import com.apexpulse.market.io.MarketFileService;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.TransactionRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FileHandlingTest {

    @TempDir
    Path tempDir;

    @Test
    void csvImportPdfExcelStatementsAndAuditLogWorkEndToEnd() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:fileio_" + System.nanoTime() + ";DB_CLOSE_ON_EXIT=FALSE";
        try (DatabaseManager db = new DatabaseManager(jdbcUrl)) {
            MarketFileService fileService = new MarketFileService(tempDir);
            UserDao userDao = new UserDao(db);
            StockDao stockDao = new StockDao(db);
            PortfolioDao portfolioDao = new PortfolioDao(db);
            TransactionDao txDao = new TransactionDao(db);

            try (MarketSimulatorEngine market = new MarketSimulatorEngine(stockDao, fileService);
                 TradingService trading = new TradingService(db, userDao, portfolioDao, txDao, market, fileService)) {

                var dematUser = trading.createUser("daman_test", "Daman Singh", "ABCDE1234F",
                        "9876543210", "Apex@4321", new java.math.BigDecimal("250000.00"));
                assertTrue(dematUser.dematId().startsWith("12081600"));
                assertEquals("ABCDE****F", dematUser.panNumber());
                assertEquals(dematUser.id(), trading.loginUser("daman_test", "Apex@4321").id());

                TransactionRecord buyTx = trading.submitOrder(new com.apexpulse.market.model.TradeRequest(
                        dematUser.id(), "RELIANCE.NS", com.apexpulse.market.model.OrderSide.BUY,
                        com.apexpulse.market.model.OrderType.MARKET, 5, null));

                // Import custom NSE stocks via CSV
                String customCsv = """
                        symbol,companyName,sector,initialPrice,volatility,drift,marketCapBillions
                        TATAPOWER.NS,Tata Power Co. Ltd.,Energy,412.50,0.018,0.0002,1310.0
                        ZOMATO.NS,Eternal Ltd.,Consumer,258.40,0.024,0.0003,2280.0
                        """;
                List<StockSnapshot> imported = market.importStocksFromCsv(customCsv);
                assertEquals(2, imported.size());
                assertEquals("TATAPOWER.NS", market.getStock("TATAPOWER.NS").getSymbol());

                PortfolioSummary summary = trading.getPortfolioSummary(dematUser.id());
                List<TransactionRecord> txs = trading.getTransactions(dematUser.id(), "ALL", "ALL", 100);
                ZonedDateTime now = ZonedDateTime.now();
                MarketFileService.StatementPeriod monthly =
                        MarketFileService.StatementPeriod.of("month", now.getYear(), now.getMonthValue());
                MarketFileService.StatementPeriod yearly =
                        MarketFileService.StatementPeriod.of("year", now.getYear(), null);

                // Export real PDF statement (valid %PDF- header)
                MarketFileService.ExportResult pdfExport = fileService.exportStatementPdf(summary, txs, monthly);
                assertTrue(Files.exists(Path.of(pdfExport.savedPath())));
                assertTrue(pdfExport.fileName().endsWith(".pdf"));
                assertEquals("%PDF-", new String(pdfExport.bytes(), 0, 5, StandardCharsets.US_ASCII));

                // Export real Excel (.xlsx ZIP container PK header)
                MarketFileService.ExportResult xlsxExport = fileService.exportStatementExcel(summary, txs, yearly);
                assertTrue(Files.exists(Path.of(xlsxExport.savedPath())));
                assertTrue(xlsxExport.fileName().endsWith(".xlsx"));
                assertEquals("PK", new String(xlsxExport.bytes(), 0, 2, StandardCharsets.US_ASCII));

                // Export CSV & JSON
                MarketFileService.ExportResult csvExport = fileService.exportPortfolioCsv(summary, txs);
                assertTrue(Files.exists(Path.of(csvExport.savedPath())));
                assertTrue(csvExport.content().contains("# Holdings"));

                MarketFileService.ExportResult jsonExport = fileService.exportPortfolioJson(summary, txs);
                assertTrue(Files.exists(Path.of(jsonExport.savedPath())));
                assertTrue(jsonExport.content().contains("\"cashBalance\""));

                List<String> auditLines = fileService.readRecentAuditLines(50);
                assertFalse(auditLines.isEmpty());

                // Contract Note PDF per trade + Tax P&L PDF + External CSV import
                var cnPdf = fileService.exportContractNotePdf(dematUser, buyTx);
                assertTrue(Files.exists(Path.of(cnPdf.savedPath())));
                assertEquals("%PDF-", new String(cnPdf.bytes(), 0, 5, StandardCharsets.US_ASCII));

                var taxReport = trading.getTaxPnlReport(dematUser.id(), "ALL");
                var taxPdf = fileService.exportTaxPnlPdf(summary, taxReport);
                assertTrue(Files.exists(Path.of(taxPdf.savedPath())));
                assertEquals("%PDF-", new String(taxPdf.bytes(), 0, 5, StandardCharsets.US_ASCII));

                var parsedExt = fileService.parseExternalHoldingsCsv("TCS.NS,4,3900.00,Zerodha", "Zerodha");
                assertEquals(1, parsedExt.size());

                assertThrows(FileStorageException.class, () -> fileService.parseStocksCsv("BAD_ROW_ONLY"));
            }
        }
    }
}

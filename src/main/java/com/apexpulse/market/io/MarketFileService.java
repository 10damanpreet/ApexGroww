package com.apexpulse.market.io;

import com.apexpulse.market.exception.FileStorageException;
import com.apexpulse.market.model.ChargesBreakdown;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.PortfolioPosition;
import com.apexpulse.market.model.PortfolioSummary;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.TaxPnlReport;
import com.apexpulse.market.model.TransactionRecord;
import com.apexpulse.market.model.UserAccount;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;

import java.awt.Color;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Handles file-based persistence, statements, and interchange using java.nio.file:
 * 1) Loading/saving stock catalog CSV seed files
 * 2) Importing custom stocks from CSV payloads
 * 3) Thread-safe append-only trade audit logging
 * 4) Generating Groww-style Monthly/Yearly/All-Time statements in PDF, Excel (.xlsx), CSV & JSON
 */
public class MarketFileService {
    private static final DateTimeFormatter FILE_TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DISPLAY_DATE =
            DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm").withZone(ZoneId.systemDefault());
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final Path dataDir;
    private final Path seedFile;
    private final Path auditLogFile;
    private final Path exportsDir;
    private final ObjectMapper mapper;
    private final Object auditLock = new Object();

    public record ExportResult(
            String fileName,
            String savedPath,
            String contentType,
            byte[] bytes,
            String textContent
    ) {
        /** Backward-compatible convenience accessor for text formats. */
        public String content() {
            return textContent != null ? textContent : new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public record StatementPeriod(String type, int year, int month, String label) {
        public static StatementPeriod of(String rawPeriod, Integer year, Integer month) {
            ZonedDateTime now = ZonedDateTime.now(IST);
            int y = (year != null && year >= 2000 && year <= 2100) ? year : now.getYear();
            int m = (month != null && month >= 1 && month <= 12) ? month : now.getMonthValue();
            String p = rawPeriod == null ? "all" : rawPeriod.trim().toLowerCase();
            return switch (p) {
                case "month", "monthly" -> new StatementPeriod(
                        "month", y, m,
                        Month.of(m).getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + y
                );
                case "year", "yearly" -> new StatementPeriod("year", y, 0, "Calendar Year " + y);
                default -> new StatementPeriod("all", 0, 0, "All-Time Account Statement");
            };
        }

        public boolean matches(Instant ts) {
            if ("all".equals(type)) {
                return true;
            }
            LocalDate date = ts.atZone(IST).toLocalDate();
            if ("year".equals(type)) {
                return date.getYear() == year;
            }
            return date.getYear() == year && date.getMonthValue() == month;
        }

        public String fileSlug() {
            if ("month".equals(type)) {
                return String.format("%d-%02d", year, month);
            }
            if ("year".equals(type)) {
                return String.valueOf(year);
            }
            return "all-time";
        }
    }

    public MarketFileService(Path dataDir) throws FileStorageException {
        this.dataDir = dataDir.toAbsolutePath().normalize();
        this.seedFile = this.dataDir.resolve("stocks-seed.csv");
        this.auditLogFile = this.dataDir.resolve("audit-trades.log");
        this.exportsDir = this.dataDir.resolve("exports");

        this.mapper = new ObjectMapper();
        this.mapper.registerModule(new JavaTimeModule());
        this.mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.mapper.enable(SerializationFeature.INDENT_OUTPUT);

        initializeDirectories();
    }

    private void initializeDirectories() throws FileStorageException {
        try {
            Files.createDirectories(dataDir);
            Files.createDirectories(exportsDir);
            if (!Files.exists(seedFile)) {
                try (InputStream in = getClass().getResourceAsStream("/seed/stocks-seed.csv")) {
                    if (in != null) {
                        Files.copy(in, seedFile, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            if (!Files.exists(auditLogFile)) {
                Files.createFile(auditLogFile);
            }
        } catch (IOException ex) {
            throw new FileStorageException("Failed to initialize market data directories at " + dataDir, ex);
        }
    }

    public List<Stock> loadSeedStocks() throws FileStorageException {
        if (!Files.exists(seedFile)) {
            throw new FileStorageException("Seed file missing: " + seedFile);
        }
        try {
            String csv = Files.readString(seedFile, StandardCharsets.UTF_8);
            return parseStocksCsv(csv);
        } catch (IOException ex) {
            throw new FileStorageException("Failed to read seed CSV file: " + seedFile, ex);
        }
    }

    public List<Stock> parseStocksCsv(String csvContent) throws FileStorageException {
        if (csvContent == null || csvContent.isBlank()) {
            throw new FileStorageException("CSV payload is empty");
        }
        List<Stock> parsed = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(csvContent))) {
            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                if (lineNum == 1 && trimmed.toLowerCase().startsWith("symbol,")) {
                    continue;
                }
                String[] parts = trimmed.split(",");
                if (parts.length < 4) {
                    throw new FileStorageException("Invalid CSV format at line " + lineNum
                            + ": expected symbol,companyName,sector,initialPrice[,volatility,drift,marketCapBillions]");
                }
                String symbol = parts[0].trim().toUpperCase();
                String companyName = parts[1].trim();
                String sector = parts[2].trim();
                BigDecimal price = new BigDecimal(parts[3].trim());
                double volatility = parts.length >= 5 && !parts[4].isBlank()
                        ? Double.parseDouble(parts[4].trim()) : 0.015;
                double drift = parts.length >= 6 && !parts[5].isBlank()
                        ? Double.parseDouble(parts[5].trim()) : 0.0002;
                double marketCap = parts.length >= 7 && !parts[6].isBlank()
                        ? Double.parseDouble(parts[6].trim()) : 120.0;

                if (symbol.isEmpty() || companyName.isEmpty() || sector.isEmpty()
                        || price.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new FileStorageException("Invalid stock values at CSV line " + lineNum);
                }
                parsed.add(new Stock(
                        symbol,
                        companyName,
                        sector,
                        price,
                        price,
                        price,
                        price,
                        price,
                        100_000L,
                        volatility,
                        drift,
                        marketCap,
                        Instant.now()
                ));
            }
        } catch (FileStorageException fse) {
            throw fse;
        } catch (Exception ex) {
            throw new FileStorageException("Failed to parse stock CSV: " + ex.getMessage(), ex);
        }
        if (parsed.isEmpty()) {
            throw new FileStorageException("No valid stock rows found in CSV");
        }
        return parsed;
    }

    public void appendTradeAuditLog(TransactionRecord tx) {
        String entry = String.format(
                "%s | txId=%d | user=%s(%d) | thread=%s | %s | %s %d %s | execPrice=%s | limit=%s | total=%s | pnl=%s | %s%n",
                tx.timestamp(),
                tx.id(),
                tx.username(),
                tx.userId(),
                tx.threadName(),
                tx.status(),
                tx.side(),
                tx.quantity(),
                tx.symbol(),
                tx.executedPrice() != null ? "INR " + tx.executedPrice().toPlainString() : "-",
                tx.limitPrice() != null ? "INR " + tx.limitPrice().toPlainString() : "-",
                "INR " + tx.totalAmount().toPlainString(),
                "INR " + tx.realizedPnl().toPlainString(),
                tx.note() != null ? tx.note() : ""
        );
        synchronized (auditLock) {
            try (BufferedWriter writer = Files.newBufferedWriter(
                    auditLogFile,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND)) {
                writer.write(entry);
            } catch (IOException ignored) {
            }
        }
    }

    public List<String> readRecentAuditLines(int maxLines) throws FileStorageException {
        synchronized (auditLock) {
            try {
                if (!Files.exists(auditLogFile)) {
                    return List.of();
                }
                List<String> allLines = Files.readAllLines(auditLogFile, StandardCharsets.UTF_8);
                int start = Math.max(0, allLines.size() - Math.max(1, maxLines));
                return List.copyOf(allLines.subList(start, allLines.size()));
            } catch (IOException ex) {
                throw new FileStorageException("Failed to read audit log file", ex);
            }
        }
    }

    public List<TransactionRecord> filterTransactionsForPeriod(
            List<TransactionRecord> allTransactions, StatementPeriod period) {
        return allTransactions.stream()
                .filter(tx -> period.matches(tx.timestamp()))
                .toList();
    }

    public ExportResult exportStatementPdf(
            PortfolioSummary summary, List<TransactionRecord> allTransactions, StatementPeriod period)
            throws FileStorageException {
        List<TransactionRecord> filtered = filterTransactionsForPeriod(allTransactions, period);
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "statement-" + summary.user().username() + "-" + period.fileSlug() + "-" + stamp + ".pdf";
        Path target = exportsDir.resolve(fileName);

        PeriodMetrics metrics = computeMetrics(filtered);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 32, 32, 32, 32);
            PdfWriter.getInstance(doc, baos);
            doc.open();

            Color brandMint = new Color(0, 179, 134);
            Color darkText = new Color(30, 41, 59);
            Color mutedText = new Color(100, 116, 139);
            Color headerBg = new Color(241, 245, 249);
            Color upGreen = new Color(5, 150, 105);
            Color downRed = new Color(225, 29, 72);

            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18, brandMint);
            Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 10, mutedText);
            Font sectionFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12, darkText);
            Font thFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f, darkText);
            Font tdFont = FontFactory.getFont(FontFactory.HELVETICA, 8.5f, darkText);
            Font boldTd = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f, darkText);

            Paragraph header = new Paragraph("ApexGroww Securities — Demat Investment & P&L Statement", titleFont);
            doc.add(header);
            Paragraph meta = new Paragraph(
                    String.format("Investor: %s (@%s)  |  Demat ID: %s  |  PAN: %s  |  Period: %s  |  Generated: %s",
                            summary.user().displayName(),
                            summary.user().username(),
                            summary.user().dematId() != null && !summary.user().dematId().isBlank()
                                    ? summary.user().dematId() : "-",
                            summary.user().panNumber() != null && !summary.user().panNumber().isBlank()
                                    ? summary.user().panNumber() : "-",
                            period.label(),
                            DISPLAY_DATE.format(Instant.now())),
                    subFont);
            meta.setSpacingAfter(12f);
            doc.add(meta);

            // Summary KPI Table
            PdfPTable kpiTable = new PdfPTable(4);
            kpiTable.setWidthPercentage(100);
            kpiTable.setSpacingAfter(14f);
            addKpiCell(kpiTable, "Current Value", "INR " + summary.investedValue().toPlainString(), headerBg, thFont, boldTd);
            addKpiCell(kpiTable, "Invested Value", "INR " + summary.totalCostBasis().toPlainString(), headerBg, thFont, boldTd);
            addKpiCell(kpiTable, "Unrealized Returns",
                    String.format("INR %s (%s%%)", summary.totalUnrealizedPnl().toPlainString(),
                            summary.totalUnrealizedPnlPercent().toPlainString()),
                    headerBg, thFont, FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f,
                            summary.totalUnrealizedPnl().compareTo(BigDecimal.ZERO) >= 0 ? upGreen : downRed));
            addKpiCell(kpiTable, "Available Cash", "INR " + summary.cashBalance().toPlainString(), headerBg, thFont, boldTd);

            addKpiCell(kpiTable, "Period Buy Volume", "INR " + metrics.buyTotal.toPlainString(), headerBg, thFont, tdFont);
            addKpiCell(kpiTable, "Period Sell Volume", "INR " + metrics.sellTotal.toPlainString(), headerBg, thFont, tdFont);
            addKpiCell(kpiTable, "Period Realized P&L", "INR " + metrics.realizedPnl.toPlainString(), headerBg, thFont,
                    FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f,
                            metrics.realizedPnl.compareTo(BigDecimal.ZERO) >= 0 ? upGreen : downRed));
            addKpiCell(kpiTable, "Period Trades (Filled)", metrics.filledCount + " / " + filtered.size(), headerBg, thFont, tdFont);
            doc.add(kpiTable);

            // Holdings Table
            Paragraph hTitle = new Paragraph("Current Portfolio Holdings (" + summary.positions().size() + ")", sectionFont);
            hTitle.setSpacingAfter(6f);
            doc.add(hTitle);

            PdfPTable hTable = new PdfPTable(new float[]{1.8f, 0.8f, 1.1f, 1.1f, 1.3f, 1.3f, 1.5f});
            hTable.setWidthPercentage(100);
            hTable.setSpacingAfter(14f);
            for (String col : List.of("Stock", "Qty", "Avg Price", "LTP", "Invested", "Current", "Net P&L")) {
                addHeaderCell(hTable, col, headerBg, thFont);
            }
            for (PortfolioPosition pos : summary.positions()) {
                addBodyCell(hTable, pos.symbol(), tdFont);
                addBodyCell(hTable, String.valueOf(pos.quantity()), tdFont);
                addBodyCell(hTable, pos.averageCostBasis().toPlainString(), tdFont);
                addBodyCell(hTable, pos.currentPrice().toPlainString(), tdFont);
                addBodyCell(hTable, pos.totalCost().toPlainString(), tdFont);
                addBodyCell(hTable, pos.marketValue().toPlainString(), tdFont);
                Font pnlFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f,
                        pos.unrealizedPnl().compareTo(BigDecimal.ZERO) >= 0 ? upGreen : downRed);
                addBodyCell(hTable, pos.unrealizedPnl().toPlainString() + " (" + pos.unrealizedPnlPercent() + "%)", pnlFont);
            }
            if (summary.positions().isEmpty()) {
                PdfPCell empty = new PdfPCell(new Phrase("No open stock holdings.", subFont));
                empty.setColspan(7);
                empty.setPadding(8f);
                hTable.addCell(empty);
            }
            doc.add(hTable);

            // Transactions Table
            Paragraph tTitle = new Paragraph("Transactions — " + period.label() + " (" + filtered.size() + ")", sectionFont);
            tTitle.setSpacingAfter(6f);
            doc.add(tTitle);

            PdfPTable tTable = new PdfPTable(new float[]{0.6f, 1.6f, 1.3f, 1.0f, 0.6f, 1.0f, 1.2f, 1.1f, 0.9f});
            tTable.setWidthPercentage(100);
            for (String col : List.of("ID", "Date", "Symbol", "Side", "Qty", "Price", "Total", "Realized P&L", "Status")) {
                addHeaderCell(tTable, col, headerBg, thFont);
            }
            for (TransactionRecord tx : filtered) {
                addBodyCell(tTable, "#" + tx.id(), tdFont);
                addBodyCell(tTable, DISPLAY_DATE.format(tx.timestamp()), tdFont);
                addBodyCell(tTable, tx.symbol(), tdFont);
                addBodyCell(tTable, tx.side() + " " + tx.orderType(), tdFont);
                addBodyCell(tTable, String.valueOf(tx.quantity()), tdFont);
                addBodyCell(tTable, tx.executedPrice() != null ? tx.executedPrice().toPlainString()
                        : (tx.limitPrice() != null ? tx.limitPrice().toPlainString() : "-"), tdFont);
                addBodyCell(tTable, tx.totalAmount().toPlainString(), tdFont);
                addBodyCell(tTable, tx.realizedPnl().toPlainString(), tdFont);
                addBodyCell(tTable, tx.status().name(), tdFont);
            }
            if (filtered.isEmpty()) {
                PdfPCell empty = new PdfPCell(new Phrase("No transactions recorded in " + period.label() + ".", subFont));
                empty.setColspan(9);
                empty.setPadding(8f);
                tTable.addCell(empty);
            }
            doc.add(tTable);
            doc.close();

            byte[] pdfBytes = baos.toByteArray();
            Files.write(target, pdfBytes);
            return new ExportResult(fileName, target.toString(), "application/pdf", pdfBytes, null);
        } catch (Exception ex) {
            throw new FileStorageException("Failed to generate PDF statement: " + ex.getMessage(), ex);
        }
    }

    public ExportResult exportStatementExcel(
            PortfolioSummary summary, List<TransactionRecord> allTransactions, StatementPeriod period)
            throws FileStorageException {
        List<TransactionRecord> filtered = filterTransactionsForPeriod(allTransactions, period);
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "statement-" + summary.user().username() + "-" + period.fileSlug() + "-" + stamp + ".xlsx";
        Path target = exportsDir.resolve(fileName);
        PeriodMetrics metrics = computeMetrics(filtered);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            try (Workbook wb = new Workbook(baos, "ApexGroww Securities", "1.0")) {
                // Sheet 1: Summary & Net P&L
                Worksheet s1 = wb.newWorksheet("Summary & P&L");
                s1.width(0, 28);
                s1.width(1, 24);
                s1.value(0, 0, "ApexGroww Investment & P&L Statement");
                s1.style(0, 0).bold().fontSize(14).set();

                writeKeyValRow(s1, 2, "Investor Name", summary.user().displayName());
                writeKeyValRow(s1, 3, "Demat BO ID", summary.user().dematId());
                writeKeyValRow(s1, 4, "PAN Number", summary.user().panNumber());
                writeKeyValRow(s1, 5, "Statement Period", period.label());
                writeKeyValRow(s1, 6, "Generated At", DISPLAY_DATE.format(Instant.now()));

                writeKeyNumRow(s1, 8, "Total Equity (INR)", summary.totalEquity().doubleValue());
                writeKeyNumRow(s1, 9, "Available Cash (INR)", summary.cashBalance().doubleValue());
                writeKeyNumRow(s1, 10, "Current Holdings Value (INR)", summary.investedValue().doubleValue());
                writeKeyNumRow(s1, 11, "Invested Cost Basis (INR)", summary.totalCostBasis().doubleValue());
                writeKeyNumRow(s1, 12, "Unrealized P&L (INR)", summary.totalUnrealizedPnl().doubleValue());
                writeKeyNumRow(s1, 13, "Period Realized P&L (INR)", metrics.realizedPnl.doubleValue());
                writeKeyNumRow(s1, 14, "Period Buy Volume (INR)", metrics.buyTotal.doubleValue());
                writeKeyNumRow(s1, 15, "Period Sell Volume (INR)", metrics.sellTotal.doubleValue());

                // Sheet 2: Holdings
                Worksheet s2 = wb.newWorksheet("Holdings");
                String[] hCols = {"Symbol", "Company", "Sector", "Qty", "Avg Cost (INR)", "Live LTP (INR)",
                        "Invested (INR)", "Current Value (INR)", "Net P&L (INR)", "Net P&L (%)"};
                for (int c = 0; c < hCols.length; c++) {
                    s2.width(c, c == 1 ? 26 : 16);
                    s2.value(0, c, hCols[c]);
                    s2.style(0, c).bold().fillColor("E6F7F2").set();
                }
                for (int i = 0; i < summary.positions().size(); i++) {
                    int r = i + 1;
                    PortfolioPosition p = summary.positions().get(i);
                    s2.value(r, 0, p.symbol());
                    s2.value(r, 1, p.companyName());
                    s2.value(r, 2, p.sector());
                    s2.value(r, 3, p.quantity());
                    setMoneyCell(s2, r, 4, p.averageCostBasis());
                    setMoneyCell(s2, r, 5, p.currentPrice());
                    setMoneyCell(s2, r, 6, p.totalCost());
                    setMoneyCell(s2, r, 7, p.marketValue());
                    setMoneyCell(s2, r, 8, p.unrealizedPnl());
                    s2.value(r, 9, p.unrealizedPnlPercent().doubleValue());
                }

                // Sheet 3: Transactions
                Worksheet s3 = wb.newWorksheet("Transactions");
                String[] tCols = {"Tx ID", "Date & Time", "Symbol", "Side", "Type", "Qty",
                        "Executed Price", "Total Amount", "Realized P&L", "Status", "Thread", "Note"};
                for (int c = 0; c < tCols.length; c++) {
                    s3.width(c, c == 1 || c == 11 ? 24 : 15);
                    s3.value(0, c, tCols[c]);
                    s3.style(0, c).bold().fillColor("E6F7F2").set();
                }
                for (int i = 0; i < filtered.size(); i++) {
                    int r = i + 1;
                    TransactionRecord tx = filtered.get(i);
                    s3.value(r, 0, tx.id());
                    s3.value(r, 1, DISPLAY_DATE.format(tx.timestamp()));
                    s3.value(r, 2, tx.symbol());
                    s3.value(r, 3, tx.side().name());
                    s3.value(r, 4, tx.orderType().name());
                    s3.value(r, 5, tx.quantity());
                    setMoneyCell(s3, r, 6, tx.executedPrice() != null ? tx.executedPrice()
                            : (tx.limitPrice() != null ? tx.limitPrice() : BigDecimal.ZERO));
                    setMoneyCell(s3, r, 7, tx.totalAmount());
                    setMoneyCell(s3, r, 8, tx.realizedPnl());
                    s3.value(r, 9, tx.status().name());
                    s3.value(r, 10, tx.threadName());
                    s3.value(r, 11, tx.note() != null ? tx.note() : "");
                }
            }
            byte[] xlsxBytes = baos.toByteArray();
            Files.write(target, xlsxBytes);
            return new ExportResult(
                    fileName,
                    target.toString(),
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    xlsxBytes,
                    null
            );
        } catch (Exception ex) {
            throw new FileStorageException("Failed to generate Excel statement: " + ex.getMessage(), ex);
        }
    }

    public ExportResult exportPortfolioCsv(PortfolioSummary summary, List<TransactionRecord> transactions)
            throws FileStorageException {
        return exportPortfolioCsv(summary, transactions, StatementPeriod.of("all", null, null));
    }

    public ExportResult exportPortfolioCsv(
            PortfolioSummary summary, List<TransactionRecord> allTransactions, StatementPeriod period)
            throws FileStorageException {
        List<TransactionRecord> transactions = filterTransactionsForPeriod(allTransactions, period);
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "portfolio-" + summary.user().username() + "-" + period.fileSlug() + "-" + stamp + ".csv";
        Path target = exportsDir.resolve(fileName);

        StringBuilder sb = new StringBuilder();
        sb.append("# ApexPulse Portfolio Report\n");
        sb.append("Account,Username,Period,CashBalance,InvestedValue,TotalEquity,UnrealizedPnL,RealizedPnL,ExportedAt\n");
        sb.append(String.format("\"%s\",%s,\"%s\",%s,%s,%s,%s,%s,%s%n%n",
                escapeCsv(summary.user().displayName()),
                summary.user().username(),
                escapeCsv(period.label()),
                summary.cashBalance().toPlainString(),
                summary.investedValue().toPlainString(),
                summary.totalEquity().toPlainString(),
                summary.totalUnrealizedPnl().toPlainString(),
                summary.totalRealizedPnl().toPlainString(),
                Instant.now()));

        sb.append("# Holdings\n");
        sb.append("Symbol,Company,Sector,Quantity,AvgCostBasis,CurrentPrice,MarketValue,UnrealizedPnL,UnrealizedPnLPercent\n");
        for (PortfolioPosition pos : summary.positions()) {
            sb.append(String.format("%s,\"%s\",%s,%d,%s,%s,%s,%s,%s%n",
                    pos.symbol(),
                    escapeCsv(pos.companyName()),
                    pos.sector(),
                    pos.quantity(),
                    pos.averageCostBasis().toPlainString(),
                    pos.currentPrice().toPlainString(),
                    pos.marketValue().toPlainString(),
                    pos.unrealizedPnl().toPlainString(),
                    pos.unrealizedPnlPercent().toPlainString()));
        }

        sb.append("\n# Transactions\n");
        sb.append("TxID,Timestamp,Symbol,Side,OrderType,Quantity,LimitPrice,ExecutedPrice,TotalAmount,RealizedPnL,Status,Thread,Note\n");
        for (TransactionRecord tx : transactions) {
            sb.append(String.format("%d,%s,%s,%s,%s,%d,%s,%s,%s,%s,%s,\"%s\",\"%s\"%n",
                    tx.id(),
                    tx.timestamp(),
                    tx.symbol(),
                    tx.side(),
                    tx.orderType(),
                    tx.quantity(),
                    tx.limitPrice() != null ? tx.limitPrice().toPlainString() : "",
                    tx.executedPrice() != null ? tx.executedPrice().toPlainString() : "",
                    tx.totalAmount().toPlainString(),
                    tx.realizedPnl().toPlainString(),
                    tx.status(),
                    escapeCsv(tx.threadName()),
                    escapeCsv(tx.note() != null ? tx.note() : "")));
        }

        String content = sb.toString();
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(target, bytes);
            return new ExportResult(fileName, target.toString(), "text/csv; charset=utf-8", bytes, content);
        } catch (IOException ex) {
            throw new FileStorageException("Failed to write CSV export to " + target, ex);
        }
    }

    public ExportResult exportPortfolioJson(PortfolioSummary summary, List<TransactionRecord> transactions)
            throws FileStorageException {
        return exportPortfolioJson(summary, transactions, StatementPeriod.of("all", null, null));
    }

    public ExportResult exportPortfolioJson(
            PortfolioSummary summary, List<TransactionRecord> allTransactions, StatementPeriod period)
            throws FileStorageException {
        List<TransactionRecord> transactions = filterTransactionsForPeriod(allTransactions, period);
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "portfolio-" + summary.user().username() + "-" + period.fileSlug() + "-" + stamp + ".json";
        Path target = exportsDir.resolve(fileName);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("exportedAt", Instant.now());
        payload.put("period", period);
        payload.put("portfolio", summary);
        payload.put("transactions", transactions);

        try {
            String json = mapper.writeValueAsString(payload);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            Files.write(target, bytes);
            return new ExportResult(fileName, target.toString(), "application/json; charset=utf-8", bytes, json);
        } catch (IOException ex) {
            throw new FileStorageException("Failed to write JSON export to " + target, ex);
        }
    }

    private record PeriodMetrics(BigDecimal buyTotal, BigDecimal sellTotal, BigDecimal realizedPnl, int filledCount) {
    }

    private static PeriodMetrics computeMetrics(List<TransactionRecord> list) {
        BigDecimal buy = BigDecimal.ZERO;
        BigDecimal sell = BigDecimal.ZERO;
        BigDecimal pnl = BigDecimal.ZERO;
        int filled = 0;
        for (TransactionRecord tx : list) {
            if (tx.status() == OrderStatus.FILLED) {
                filled++;
                String noteUpper = tx.note() != null ? tx.note().trim().toUpperCase() : "";
                boolean isCorpAction = noteUpper.startsWith("DIVIDEND")
                        || noteUpper.startsWith("SPLIT:")
                        || noteUpper.startsWith("BONUS:");
                if (!isCorpAction) {
                    if (tx.side() == OrderSide.BUY) {
                        buy = buy.add(tx.totalAmount());
                    } else {
                        sell = sell.add(tx.totalAmount());
                    }
                }
                pnl = pnl.add(tx.realizedPnl());
            }
        }
        return new PeriodMetrics(
                buy.setScale(2, RoundingMode.HALF_UP),
                sell.setScale(2, RoundingMode.HALF_UP),
                pnl.setScale(2, RoundingMode.HALF_UP),
                filled
        );
    }

    private static void addKpiCell(PdfPTable table, String label, String value, Color bg, Font lFont, Font vFont) {
        PdfPCell cell = new PdfPCell();
        cell.setBackgroundColor(bg);
        cell.setPadding(7f);
        Paragraph p1 = new Paragraph(label, lFont);
        Paragraph p2 = new Paragraph(value, vFont);
        p2.setSpacingBefore(2f);
        cell.addElement(p1);
        cell.addElement(p2);
        table.addCell(cell);
    }

    private static void addHeaderCell(PdfPTable table, String text, Color bg, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBackgroundColor(bg);
        cell.setHorizontalAlignment(Element.ALIGN_LEFT);
        cell.setPadding(5f);
        table.addCell(cell);
    }

    private static void addBodyCell(PdfPTable table, String text, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setPadding(4.5f);
        table.addCell(cell);
    }

    private static void writeKeyValRow(Worksheet ws, int row, String k, String v) {
        ws.value(row, 0, k);
        ws.style(row, 0).bold().set();
        ws.value(row, 1, v);
    }

    private static void writeKeyNumRow(Worksheet ws, int row, String k, double v) {
        ws.value(row, 0, k);
        ws.style(row, 0).bold().set();
        ws.value(row, 1, v);
        ws.style(row, 1).format("#,##0.00").set();
    }

    private static void setMoneyCell(Worksheet ws, int row, int col, BigDecimal val) {
        ws.value(row, col, val.doubleValue());
        ws.style(row, col).format("#,##0.00").set();
    }

    private static String escapeCsv(String value) {
        return value.replace("\"", "\"\"");
    }

    public Path getAuditLogFile() {
        return auditLogFile;
    }

    public record ExternalHoldingCsvRow(
            String symbol,
            String brokerName,
            int quantity,
            BigDecimal avgBuyPrice,
            String buyDate
    ) {
    }

    /** Parses external broker portfolio CSV (supports symbol,quantity,avgBuyPrice[,broker,buyDate]). */
    public List<ExternalHoldingCsvRow> parseExternalHoldingsCsv(String csvContent, String defaultBroker)
            throws FileStorageException {
        if (csvContent == null || csvContent.isBlank()) {
            throw new FileStorageException("External holdings CSV payload is empty");
        }
        String fallbackBroker = (defaultBroker == null || defaultBroker.isBlank()) ? "Zerodha/External" : defaultBroker.trim();
        String today = LocalDate.now(IST).toString();
        List<ExternalHoldingCsvRow> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(csvContent))) {
            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                String lower = trimmed.toLowerCase();
                if (lineNum == 1 && (lower.startsWith("symbol,") || lower.startsWith("instrument,"))) {
                    continue;
                }
                String[] parts = trimmed.split(",");
                if (parts.length < 3) {
                    throw new FileStorageException("Invalid external portfolio CSV at line " + lineNum
                            + ": expected symbol,quantity,avgBuyPrice[,brokerName,buyDate]");
                }
                String sym = Stock.normalizeSymbol(parts[0].replace("\"", "").trim());
                int qty = Integer.parseInt(parts[1].replace("\"", "").trim());
                BigDecimal avg = new BigDecimal(parts[2].replace("\"", "").trim()).setScale(2, RoundingMode.HALF_UP);
                String broker = parts.length >= 4 && !parts[3].isBlank() ? parts[3].replace("\"", "").trim() : fallbackBroker;
                String buyDate = parts.length >= 5 && !parts[4].isBlank() ? parts[4].replace("\"", "").trim() : today;
                if (qty <= 0 || avg.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new FileStorageException("Positive qty and avg price required at CSV line " + lineNum);
                }
                rows.add(new ExternalHoldingCsvRow(sym, broker, qty, avg, buyDate));
            }
        } catch (FileStorageException fse) {
            throw fse;
        } catch (Exception ex) {
            throw new FileStorageException("Failed parsing external holdings CSV: " + ex.getMessage(), ex);
        }
        if (rows.isEmpty()) {
            throw new FileStorageException("No valid external holdings found in CSV");
        }
        return rows;
    }

    /** Generates a real SEBI/NSE-style PDF Broker Contract Note with itemized statutory charges for a filled trade. */
    public ExportResult exportContractNotePdf(UserAccount.UserAccountSnapshot user, TransactionRecord tx)
            throws FileStorageException {
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "contract-note-" + tx.id() + "-" + stamp + ".pdf";
        Path target = exportsDir.resolve(fileName);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 34, 34, 32, 32);
            PdfWriter.getInstance(doc, baos);
            doc.open();

            Color brandMint = new Color(0, 179, 134);
            Color darkText = new Color(30, 41, 59);
            Color mutedText = new Color(100, 116, 139);
            Color headerBg = new Color(241, 245, 249);
            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16, brandMint);
            Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 9.5f, mutedText);
            Font thFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9f, darkText);
            Font tdFont = FontFactory.getFont(FontFactory.HELVETICA, 9f, darkText);

            doc.add(new Paragraph("ApexGroww Securities Pvt. Ltd. — ELECTRONIC CONTRACT NOTE (Paper Simulation)", titleFont));
            Paragraph clientMeta = new Paragraph(String.format(
                    "Contract Note No: CN-%d  |  Client: %s (%s)  |  BO ID: %s  |  PAN: %s\nTrade Timestamp: %s  |  Settlement Cycle: T+1 Rolling",
                    tx.id(), user.displayName(), user.username(), user.dematId(), user.panNumber(),
                    DISPLAY_DATE.format(tx.timestamp())), subFont);
            clientMeta.setSpacingAfter(12f);
            doc.add(clientMeta);

            PdfPTable tradeTbl = new PdfPTable(new float[]{1.2f, 1.4f, 1.0f, 0.8f, 0.8f, 1.1f, 1.3f});
            tradeTbl.setWidthPercentage(100);
            tradeTbl.setSpacingAfter(14f);
            for (String h : List.of("Order/Trade #", "Security", "Side / Product", "Validity", "Qty", "Exec Price", "Gross Trade Value")) {
                addHeaderCell(tradeTbl, h, headerBg, thFont);
            }
            addBodyCell(tradeTbl, "#" + tx.id(), tdFont);
            addBodyCell(tradeTbl, tx.symbol(), tdFont);
            addBodyCell(tradeTbl, tx.side() + " (" + tx.productType() + ")", tdFont);
            addBodyCell(tradeTbl, tx.validity().name(), tdFont);
            addBodyCell(tradeTbl, String.valueOf(tx.quantity()), tdFont);
            addBodyCell(tradeTbl, tx.executedPrice() != null ? "INR " + tx.executedPrice().toPlainString() : "-", tdFont);
            addBodyCell(tradeTbl, "INR " + tx.totalAmount().toPlainString(), tdFont);
            doc.add(tradeTbl);

            ChargesBreakdown ch = tx.charges() != null ? tx.charges() : ChargesBreakdown.zero(tx.totalAmount());
            PdfPTable chTbl = new PdfPTable(new float[]{3.2f, 1.5f});
            chTbl.setWidthPercentage(100);
            chTbl.setSpacingAfter(14f);
            addHeaderCell(chTbl, "Statutory Levies & Brokerage Breakdown", headerBg, thFont);
            addHeaderCell(chTbl, "Amount (INR)", headerBg, thFont);
            addChargeRow(chTbl, "Pay-in / Pay-out Gross Value", ch.grossAmount(), tdFont);
            addChargeRow(chTbl, "Brokerage (CNC 0% / MIS 0.05% cap INR 20)", ch.brokerage(), tdFont);
            addChargeRow(chTbl, "Securities Transaction Tax (STT)", ch.stt(), tdFont);
            addChargeRow(chTbl, "Exchange Transaction + SEBI + Stamp Duty + DP",
                    ch.exchangeTxnFee().add(ch.sebiFee()).add(ch.stampDuty()).add(ch.dpCharge()), tdFont);
            addChargeRow(chTbl, "Integrated GST (18% on Brokerage/Txn/SEBI)", ch.gst(), tdFont);
            addChargeRow(chTbl, "Total Statutory Taxes & Charges", ch.totalCharges(), thFont);
            addChargeRow(chTbl, "NET OBLIGATION (" + (tx.side() == OrderSide.BUY ? "Payable by Client" : "Receivable by Client") + ")",
                    tx.netAmount() != null ? tx.netAmount() : tx.totalAmount(), thFont);
            doc.add(chTbl);

            doc.add(new Paragraph("Educational Disclaimer: Simulated equity contract note generated by ApexGroww for learning & testing purposes only.", subFont));
            doc.close();
            byte[] pdfBytes = baos.toByteArray();
            Files.write(target, pdfBytes);
            return new ExportResult(fileName, target.toString(), "application/pdf", pdfBytes, null);
        } catch (Exception ex) {
            throw new FileStorageException("Failed to generate Contract Note PDF: " + ex.getMessage(), ex);
        }
    }

    /** Exports FIFO STCG/LTCG Capital Gains Tax P&L report PDF for ITR reconciliation. */
    public ExportResult exportTaxPnlPdf(PortfolioSummary summary, TaxPnlReport report) throws FileStorageException {
        String stamp = FILE_TS_FORMAT.format(Instant.now());
        String fileName = "tax-pnl-" + summary.user().username() + "-" + stamp + ".pdf";
        Path target = exportsDir.resolve(fileName);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 32, 32, 32, 32);
            PdfWriter.getInstance(doc, baos);
            doc.open();

            Color brandMint = new Color(0, 179, 134);
            Color darkText = new Color(30, 41, 59);
            Color headerBg = new Color(241, 245, 249);
            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 17, brandMint);
            Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 9.5f, new Color(100, 116, 139));
            Font thFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f, darkText);
            Font tdFont = FontFactory.getFont(FontFactory.HELVETICA, 8.5f, darkText);

            doc.add(new Paragraph("ApexGroww — FIFO Capital Gains & Tax P&L Statement (" + report.financialYear() + ")", titleFont));
            Paragraph meta = new Paragraph(String.format(
                    "Investor: %s (@%s) | Demat: %s | PAN: %s | XIRR: %.2f%% | NIFTY Benchmark: %.2f%% | Alpha: %+.2f%%",
                    summary.user().displayName(), summary.user().username(), summary.user().dematId(), summary.user().panNumber(),
                    report.xirrPercent(), report.benchmarkNiftyPercent(), report.alphaPercent()), subFont);
            meta.setSpacingAfter(12f);
            doc.add(meta);

            PdfPTable kpi = new PdfPTable(4);
            kpi.setWidthPercentage(100);
            kpi.setSpacingAfter(12f);
            addKpiCell(kpi, "Equity STCG / LTCG",
                    "INR " + report.stcgProfit().toPlainString() + " / " + report.ltcgProfit().toPlainString(), headerBg, thFont, thFont);
            addKpiCell(kpi, "MF STCG / LTCG",
                    "INR " + report.mfStcgProfit().toPlainString() + " / " + report.mfLtcgProfit().toPlainString(), headerBg, thFont, thFont);
            addKpiCell(kpi, "Est. Total Tax (Eq + MF)",
                    "INR " + report.estimatedStcgTax().add(report.estimatedLtcgTax()).add(report.estimatedMfTax()).toPlainString(), headerBg, thFont, thFont);
            addKpiCell(kpi, "Charges + Dividends", "INR " + report.totalChargesPaid() + " / INR " + report.dividendIncome(), headerBg, thFont, tdFont);
            doc.add(kpi);

            PdfPTable lotTbl = new PdfPTable(new float[]{1.4f, 0.7f, 1.3f, 1.3f, 0.8f, 0.9f, 1.3f, 1.3f, 1.2f});
            lotTbl.setWidthPercentage(100);
            for (String h : List.of("Symbol / Scheme", "Qty/Units", "Buy Date", "Sell Date", "Days", "Bucket", "Buy Cost", "Net Sale", "Gain/Loss")) {
                addHeaderCell(lotTbl, h, headerBg, thFont);
            }
            List<TaxPnlReport.TaxMatchEntry> combinedEntries = new ArrayList<>();
            combinedEntries.addAll(report.entries());
            if (report.mfEntries() != null) {
                combinedEntries.addAll(report.mfEntries());
            }
            for (TaxPnlReport.TaxMatchEntry e : combinedEntries) {
                addBodyCell(lotTbl, e.symbol(), tdFont);
                addBodyCell(lotTbl, String.valueOf(e.quantity()), tdFont);
                addBodyCell(lotTbl, DISPLAY_DATE.format(e.buyDate()), tdFont);
                addBodyCell(lotTbl, DISPLAY_DATE.format(e.sellDate()), tdFont);
                addBodyCell(lotTbl, String.valueOf(e.holdingDays()), tdFont);
                addBodyCell(lotTbl, e.category(), thFont);
                addBodyCell(lotTbl, e.buyValueWithCharges().toPlainString(), tdFont);
                addBodyCell(lotTbl, e.sellValueNetOfCharges().toPlainString(), tdFont);
                addBodyCell(lotTbl, e.gainOrLoss().toPlainString(), thFont);
            }
            if (combinedEntries.isEmpty()) {
                PdfPCell empty = new PdfPCell(new Phrase("No closed FIFO delivery or mutual fund lots realized in " + report.financialYear() + ".", subFont));
                empty.setColspan(9);
                empty.setPadding(8f);
                lotTbl.addCell(empty);
            }
            doc.add(lotTbl);
            doc.close();
            byte[] bytes = baos.toByteArray();
            Files.write(target, bytes);
            return new ExportResult(fileName, target.toString(), "application/pdf", bytes, null);
        } catch (Exception ex) {
            throw new FileStorageException("Failed generating Tax P&L PDF: " + ex.getMessage(), ex);
        }
    }

    private static void addChargeRow(PdfPTable tbl, String label, BigDecimal val, Font font) {
        addBodyCell(tbl, label, font);
        addBodyCell(tbl, "INR " + val.toPlainString(), font);
    }

    public record CorporateActionCsvRow(String symbol, String actionType, BigDecimal ratioOrAmount, String exDate, String description) {
    }

    public List<CorporateActionCsvRow> parseCorporateActionsCsv(String csvContent) throws FileStorageException {
        if (csvContent == null || csvContent.isBlank()) {
            throw new FileStorageException("Corporate actions CSV payload is empty");
        }
        List<CorporateActionCsvRow> rows = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new java.io.StringReader(csvContent))) {
            String line;
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.toLowerCase().startsWith("symbol")) {
                    continue;
                }
                String[] parts = trimmed.split(",", 5);
                if (parts.length < 4) continue;
                String sym = Stock.normalizeSymbol(parts[0]);
                String type = parts[1].trim().toUpperCase();
                if (!List.of("DIVIDEND", "SPLIT", "BONUS").contains(type)) continue;
                BigDecimal val = new BigDecimal(parts[2].trim());
                String exDate = parts[3].trim();
                String desc = parts.length >= 5 && !parts[4].isBlank() ? parts[4].trim() : (type + " on " + sym);
                rows.add(new CorporateActionCsvRow(sym, type, val, exDate, desc));
            }
        } catch (Exception ex) {
            throw new FileStorageException("Invalid corporate actions CSV: " + ex.getMessage(), ex);
        }
        if (rows.isEmpty()) {
            throw new FileStorageException("No valid DIVIDEND/SPLIT/BONUS rows found in CSV");
        }
        return rows;
    }

    public Path getSeedFile() {
        return seedFile;
    }

    public Path getExportsDir() {
        return exportsDir;
    }
}

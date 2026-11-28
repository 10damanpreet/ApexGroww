package com.apexpulse.market.engine;

import com.apexpulse.market.db.MarketConfigDao;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.OrderSide;
import com.apexpulse.market.model.OrderStatus;
import com.apexpulse.market.model.ProductType;
import com.apexpulse.market.model.TaxPnlReport;
import com.apexpulse.market.model.TransactionRecord;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes unbounded FIFO Tax P&L for both Equities and Mutual Funds, applying effective-dated
 * tax rates from MarketRulesConfig by each trade's sale date across financial years, adjusting
 * open FIFO lots on splits/bonuses, and solving Newton-Raphson XIRR vs NIFTY 50.
 */
public class TaxPnlService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final class OpenLot {
        int remainingQty;
        BigDecimal unitCostWithCharges;
        final Instant acquiredAt;

        OpenLot(int qty, BigDecimal unitCostWithCharges, Instant acquiredAt) {
            this.remainingQty = qty;
            this.unitCostWithCharges = unitCostWithCharges;
            this.acquiredAt = acquiredAt;
        }
    }

    private record CashFlow(Instant date, double amount) {
    }

    public TaxPnlReport computeTaxReport(
            long userId,
            String financialYear,
            List<TransactionRecord> rawTransactions,
            BigDecimal currentEquityValue,
            double benchmarkNiftyPercent
    ) {
        return computeTaxReport(userId, financialYear, rawTransactions, List.of(),
                currentEquityValue, benchmarkNiftyPercent, null);
    }

    public TaxPnlReport computeTaxReport(
            long userId,
            String financialYear,
            List<TransactionRecord> rawTransactions,
            List<TaxPnlReport.TaxMatchEntry> mfRedemptions,
            BigDecimal currentEquityValue,
            double benchmarkNiftyPercent,
            MarketConfigDao configDao
    ) {
        String fyLabel = normalizeFinancialYear(financialYear);
        List<TransactionRecord> chronological = rawTransactions.stream()
                .filter(tx -> tx.status() == OrderStatus.FILLED)
                .sorted(Comparator.comparing(TransactionRecord::timestamp).thenComparingLong(TransactionRecord::id))
                .toList();

        Map<String, Deque<OpenLot>> fifoQueues = new HashMap<>();
        List<TaxPnlReport.TaxMatchEntry> matchEntries = new ArrayList<>();
        List<CashFlow> xirrFlows = new ArrayList<>();

        BigDecimal stcgProfit = BigDecimal.ZERO;
        BigDecimal ltcgProfit = BigDecimal.ZERO;
        BigDecimal stcgTaxAcc = BigDecimal.ZERO;
        BigDecimal intradayPnl = BigDecimal.ZERO;
        BigDecimal totalCharges = BigDecimal.ZERO;
        BigDecimal dividendIncome = BigDecimal.ZERO;

        for (TransactionRecord tx : chronological) {
            boolean inFy = matchesFinancialYear(tx.timestamp(), fyLabel);
            BigDecimal net = tx.netAmount() != null ? tx.netAmount() : tx.totalAmount();
            BigDecimal txCharges = tx.charges() != null ? tx.charges().totalCharges() : BigDecimal.ZERO;
            if (inFy) {
                totalCharges = totalCharges.add(txCharges);
            }

            String noteUpper = tx.note() != null ? tx.note().trim().toUpperCase() : "";
            if (noteUpper.startsWith("DIVIDEND")) {
                BigDecimal divAmt = tx.realizedPnl() != null && tx.realizedPnl().compareTo(BigDecimal.ZERO) > 0
                        ? tx.realizedPnl() : net;
                if (inFy) {
                    dividendIncome = dividendIncome.add(divAmt);
                }
                xirrFlows.add(new CashFlow(tx.timestamp(), divAmt.doubleValue()));
                continue;
            }
            if (noteUpper.startsWith("SPLIT:") || noteUpper.startsWith("BONUS:")) {
                int mult = parseMultiplierFromNote(noteUpper);
                if (mult > 1) {
                    Deque<OpenLot> lots = fifoQueues.get(tx.symbol());
                    if (lots != null) {
                        for (OpenLot lot : lots) {
                            lot.remainingQty *= mult;
                            lot.unitCostWithCharges = lot.unitCostWithCharges
                                    .divide(BigDecimal.valueOf(mult), 4, RoundingMode.HALF_UP);
                        }
                    }
                }
                continue;
            }

            if (tx.side() == OrderSide.BUY) {
                xirrFlows.add(new CashFlow(tx.timestamp(), -net.doubleValue()));
                if (tx.productType() == ProductType.MIS) {
                    continue;
                }
                BigDecimal unitCost = tx.quantity() > 0
                        ? net.divide(BigDecimal.valueOf(tx.quantity()), 4, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                fifoQueues.computeIfAbsent(tx.symbol(), k -> new ArrayDeque<>())
                        .addLast(new OpenLot(tx.quantity(), unitCost, tx.timestamp()));
            } else if (tx.side() == OrderSide.SELL) {
                xirrFlows.add(new CashFlow(tx.timestamp(), net.doubleValue()));
                if (tx.productType() == ProductType.MIS) {
                    if (inFy && tx.realizedPnl() != null) {
                        intradayPnl = intradayPnl.add(tx.realizedPnl());
                    }
                    continue;
                }

                LocalDate saleDateIst = tx.timestamp().atZone(IST).toLocalDate();
                MarketRulesConfig saleRule = configDao != null
                        ? configDao.getEffectiveRules(saleDateIst)
                        : MarketRulesConfig.defaults();

                Deque<OpenLot> lots = fifoQueues.computeIfAbsent(tx.symbol(), k -> new ArrayDeque<>());
                BigDecimal sellUnitNet = tx.quantity() > 0
                        ? net.divide(BigDecimal.valueOf(tx.quantity()), 4, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;

                int remainingToSell = tx.quantity();
                while (remainingToSell > 0 && !lots.isEmpty()) {
                    OpenLot lot = lots.peekFirst();
                    int take = Math.min(remainingToSell, lot.remainingQty);
                    BigDecimal buyVal = lot.unitCostWithCharges.multiply(BigDecimal.valueOf(take))
                            .setScale(2, RoundingMode.HALF_UP);
                    BigDecimal sellVal = sellUnitNet.multiply(BigDecimal.valueOf(take))
                            .setScale(2, RoundingMode.HALF_UP);
                    BigDecimal gain = sellVal.subtract(buyVal).setScale(2, RoundingMode.HALF_UP);
                    long holdingDays = Math.max(0L, ChronoUnit.DAYS.between(lot.acquiredAt, tx.timestamp()));
                    String category = holdingDays >= 365 ? "LTCG" : "STCG";

                    if (inFy) {
                        matchEntries.add(new TaxPnlReport.TaxMatchEntry(
                                tx.symbol(), take, lot.acquiredAt, tx.timestamp(),
                                holdingDays, category, buyVal, sellVal, gain
                        ));
                        if ("LTCG".equals(category)) {
                            ltcgProfit = ltcgProfit.add(gain);
                        } else {
                            stcgProfit = stcgProfit.add(gain);
                            if (gain.compareTo(BigDecimal.ZERO) > 0) {
                                stcgTaxAcc = stcgTaxAcc.add(gain.multiply(saleRule.stcgTaxRate()));
                            }
                        }
                    }
                    lot.remainingQty -= take;
                    remainingToSell -= take;
                    if (lot.remainingQty <= 0) {
                        lots.pollFirst();
                    }
                }
            }
        }

        // Process Mutual Fund redemptions for the same financial year
        BigDecimal mfStcgProfit = BigDecimal.ZERO;
        BigDecimal mfLtcgProfit = BigDecimal.ZERO;
        BigDecimal mfStcgTaxAcc = BigDecimal.ZERO;
        List<TaxPnlReport.TaxMatchEntry> mfInFy = new ArrayList<>();
        if (mfRedemptions != null) {
            for (TaxPnlReport.TaxMatchEntry mf : mfRedemptions) {
                if (!matchesFinancialYear(mf.sellDate(), fyLabel)) {
                    continue;
                }
                mfInFy.add(mf);
                xirrFlows.add(new CashFlow(mf.buyDate(), -mf.buyValueWithCharges().doubleValue()));
                xirrFlows.add(new CashFlow(mf.sellDate(), mf.sellValueNetOfCharges().doubleValue()));
                LocalDate saleDateIst = mf.sellDate().atZone(IST).toLocalDate();
                MarketRulesConfig saleRule = configDao != null
                        ? configDao.getEffectiveRules(saleDateIst)
                        : MarketRulesConfig.defaults();
                if (mf.category() != null && mf.category().contains("LTCG")) {
                    mfLtcgProfit = mfLtcgProfit.add(mf.gainOrLoss());
                } else {
                    mfStcgProfit = mfStcgProfit.add(mf.gainOrLoss());
                    if (mf.gainOrLoss().compareTo(BigDecimal.ZERO) > 0) {
                        mfStcgTaxAcc = mfStcgTaxAcc.add(mf.gainOrLoss().multiply(saleRule.stcgTaxRate()));
                    }
                }
            }
        }

        if (currentEquityValue != null && currentEquityValue.compareTo(BigDecimal.ZERO) > 0) {
            xirrFlows.add(new CashFlow(Instant.now(), currentEquityValue.doubleValue()));
        }

        MarketRulesConfig endRule = configDao != null
                ? configDao.getEffectiveRules(LocalDate.now(IST))
                : MarketRulesConfig.defaults();

        BigDecimal stcgTax = stcgProfit.compareTo(BigDecimal.ZERO) > 0
                ? stcgTaxAcc.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        // Sec 112A LTCG shared Rs 1.25L annual exemption across Equity + Equity Mutual Funds
        BigDecimal combinedLtcg = ltcgProfit.add(mfLtcgProfit);
        BigDecimal combinedTaxableLtcg = combinedLtcg.subtract(endRule.ltcgExemption()).max(BigDecimal.ZERO);
        BigDecimal combinedLtcgTax = combinedTaxableLtcg.multiply(endRule.ltcgTaxRate()).setScale(2, RoundingMode.HALF_UP);

        BigDecimal equityLtcgTax = combinedLtcg.compareTo(BigDecimal.ZERO) > 0 && ltcgProfit.compareTo(BigDecimal.ZERO) > 0
                ? combinedLtcgTax.multiply(ltcgProfit).divide(combinedLtcg, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal mfLtcgTax = combinedLtcgTax.subtract(equityLtcgTax).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal mfTax = (mfStcgProfit.compareTo(BigDecimal.ZERO) > 0 ? mfStcgTaxAcc : BigDecimal.ZERO)
                .add(mfLtcgTax).setScale(2, RoundingMode.HALF_UP);

        double xirrPct = computeXirrPercent(xirrFlows);
        double alphaPct = Math.round((xirrPct - benchmarkNiftyPercent) * 100.0) / 100.0;

        return new TaxPnlReport(
                userId,
                fyLabel,
                stcgProfit.setScale(2, RoundingMode.HALF_UP),
                ltcgProfit.setScale(2, RoundingMode.HALF_UP),
                mfStcgProfit.setScale(2, RoundingMode.HALF_UP),
                mfLtcgProfit.setScale(2, RoundingMode.HALF_UP),
                intradayPnl.setScale(2, RoundingMode.HALF_UP),
                totalCharges.setScale(2, RoundingMode.HALF_UP),
                dividendIncome.setScale(2, RoundingMode.HALF_UP),
                stcgTax,
                equityLtcgTax,
                mfTax,
                xirrPct,
                Math.round(benchmarkNiftyPercent * 100.0) / 100.0,
                alphaPct,
                matchEntries,
                mfInFy
        );
    }

    public double computeXirrPercentFromTrades(List<TransactionRecord> trades, BigDecimal terminalPortfolioValue) {
        List<CashFlow> flows = new ArrayList<>();
        for (TransactionRecord tx : trades) {
            if (tx.status() != OrderStatus.FILLED) continue;
            BigDecimal net = tx.netAmount() != null ? tx.netAmount() : tx.totalAmount();
            String noteUpper = tx.note() != null ? tx.note().trim().toUpperCase() : "";
            if (noteUpper.startsWith("DIVIDEND")) {
                BigDecimal divAmt = tx.realizedPnl() != null && tx.realizedPnl().compareTo(BigDecimal.ZERO) > 0
                        ? tx.realizedPnl() : net;
                flows.add(new CashFlow(tx.timestamp(), divAmt.doubleValue()));
            } else if (noteUpper.startsWith("SPLIT:") || noteUpper.startsWith("BONUS:")) {
                continue;
            } else if (tx.side() == OrderSide.BUY) {
                flows.add(new CashFlow(tx.timestamp(), -net.doubleValue()));
            } else if (tx.side() == OrderSide.SELL) {
                flows.add(new CashFlow(tx.timestamp(), net.doubleValue()));
            }
        }
        if (terminalPortfolioValue != null && terminalPortfolioValue.compareTo(BigDecimal.ZERO) > 0) {
            flows.add(new CashFlow(Instant.now(), terminalPortfolioValue.doubleValue()));
        }
        return computeXirrPercent(flows);
    }

    private static int parseMultiplierFromNote(String noteUpper) {
        int xIdx = noteUpper.indexOf("X");
        if (xIdx < 0) return 1;
        StringBuilder digits = new StringBuilder();
        for (int i = xIdx + 1; i < noteUpper.length(); i++) {
            char c = noteUpper.charAt(i);
            if (Character.isDigit(c)) {
                digits.append(c);
            } else if (digits.length() > 0) {
                break;
            }
        }
        try {
            return digits.length() > 0 ? Math.max(1, Integer.parseInt(digits.toString())) : 1;
        } catch (NumberFormatException ex) {
            return 1;
        }
    }

    private double computeXirrPercent(List<CashFlow> flows) {
        if (flows.size() < 2) {
            return 0.0;
        }
        double totalOut = 0.0;
        double totalIn = 0.0;
        for (CashFlow cf : flows) {
            if (cf.amount < 0) totalOut += -cf.amount;
            else totalIn += cf.amount;
        }
        if (totalOut <= 0.0 || totalIn <= 0.0) {
            return 0.0;
        }

        Instant t0 = flows.stream().map(CashFlow::date).min(Instant::compareTo).orElse(Instant.now());
        Instant tMax = flows.stream().map(CashFlow::date).max(Instant::compareTo).orElse(Instant.now());
        long totalSpanSeconds = Math.max(0L, ChronoUnit.SECONDS.between(t0, tMax));
        if (totalSpanSeconds < 86_400L) {
            double roi = ((totalIn - totalOut) / totalOut) * 100.0;
            return Math.round(Math.max(-99.0, Math.min(500.0, roi)) * 100.0) / 100.0;
        }

        double[] years = new double[flows.size()];
        for (int i = 0; i < flows.size(); i++) {
            double days = Math.max(0.0, ChronoUnit.SECONDS.between(t0, flows.get(i).date) / 86_400.0);
            years[i] = days / 365.0;
        }

        double rate = 0.12;
        for (int iter = 0; iter < 60; iter++) {
            double npv = 0.0;
            double deriv = 0.0;
            double base = Math.max(0.01, 1.0 + rate);
            for (int i = 0; i < flows.size(); i++) {
                double cf = flows.get(i).amount;
                double t = years[i];
                double factor = Math.pow(base, t);
                npv += cf / factor;
                if (t > 0.0) {
                    deriv -= (t * cf) / (factor * base);
                }
            }
            if (Math.abs(npv) < 1e-4) break;
            if (Math.abs(deriv) < 1e-8) break;
            double nextRate = rate - npv / deriv;
            rate = Math.max(-0.95, Math.min(10.0, nextRate));
        }
        return Math.round(rate * 10000.0) / 100.0;
    }

    private static String normalizeFinancialYear(String raw) {
        if (raw == null || raw.isBlank()) {
            LocalDate now = LocalDate.now(IST);
            int startYear = now.getMonthValue() >= 4 ? now.getYear() : now.getYear() - 1;
            return "FY" + startYear + "-" + String.format("%02d", (startYear + 1) % 100);
        }
        return raw.trim().toUpperCase();
    }

    private static boolean matchesFinancialYear(Instant ts, String fyLabel) {
        if ("ALL".equalsIgnoreCase(fyLabel)) {
            return true;
        }
        LocalDate d = ts.atZone(IST).toLocalDate();
        int fyStart = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        String txFy = "FY" + fyStart + "-" + String.format("%02d", (fyStart + 1) % 100);
        return txFy.equalsIgnoreCase(fyLabel);
    }
}

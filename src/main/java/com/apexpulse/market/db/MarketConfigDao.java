package com.apexpulse.market.db;

import com.apexpulse.market.exception.PersistenceException;
import com.apexpulse.market.model.MarketRulesConfig;
import com.apexpulse.market.model.NseHoliday;
import com.apexpulse.market.model.TaxPnlReport;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Persists effective-dated market rules (statutory charges, STCG/LTCG tax rates, circuits, tick size),
 * the NSE holiday calendar, and Mutual Fund FIFO purchase lots / realized capital gains.
 */
public class MarketConfigDao {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final DatabaseManager db;

    public record MfTaxLotRow(
            long id,
            long userId,
            String schemeCode,
            String schemeName,
            String category,
            BigDecimal originalUnits,
            BigDecimal remainingUnits,
            BigDecimal costPerUnit,
            Instant acquiredAt
    ) {
    }

    public MarketConfigDao(DatabaseManager db) {
        this.db = db;
    }

    public MarketRulesConfig getEffectiveRules(LocalDate asOfDate) {
        String dateStr = (asOfDate != null ? asOfDate : LocalDate.now(IST)).toString();
        String sql = """
                SELECT id, effective_from, cnc_brokerage_rate, mis_brokerage_rate, mis_brokerage_cap,
                       stt_delivery_rate, stt_intraday_sell_rate, exchange_txn_nse_rate, exchange_txn_bse_rate,
                       sebi_turnover_rate, stamp_duty_cnc_buy_rate, stamp_duty_mis_buy_rate, gst_rate,
                       dp_charge_cnc_sell, stcg_tax_rate, ltcg_tax_rate, ltcg_exemption, circuit_limit_pct, tick_size
                FROM market_rules_config
                WHERE effective_from <= ?
                ORDER BY effective_from DESC, id DESC
                LIMIT 1
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, dateStr);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRuleRow(rs);
                }
            }
        } catch (SQLException ignored) {
        }
        return MarketRulesConfig.defaults();
    }

    public List<MarketRulesConfig> listAllRules() throws PersistenceException {
        String sql = """
                SELECT id, effective_from, cnc_brokerage_rate, mis_brokerage_rate, mis_brokerage_cap,
                       stt_delivery_rate, stt_intraday_sell_rate, exchange_txn_nse_rate, exchange_txn_bse_rate,
                       sebi_turnover_rate, stamp_duty_cnc_buy_rate, stamp_duty_mis_buy_rate, gst_rate,
                       dp_charge_cnc_sell, stcg_tax_rate, ltcg_tax_rate, ltcg_exemption, circuit_limit_pct, tick_size
                FROM market_rules_config ORDER BY effective_from DESC, id DESC
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<MarketRulesConfig> list = new ArrayList<>();
            while (rs.next()) {
                list.add(mapRuleRow(rs));
            }
            return list;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading market rules config", ex);
        }
    }

    public MarketRulesConfig saveRuleRevision(MarketRulesConfig cfg) throws PersistenceException {
        String sql = """
                INSERT INTO market_rules_config (
                    effective_from, cnc_brokerage_rate, mis_brokerage_rate, mis_brokerage_cap,
                    stt_delivery_rate, stt_intraday_sell_rate, exchange_txn_nse_rate, exchange_txn_bse_rate,
                    sebi_turnover_rate, stamp_duty_cnc_buy_rate, stamp_duty_mis_buy_rate, gst_rate,
                    dp_charge_cnc_sell, stcg_tax_rate, ltcg_tax_rate, ltcg_exemption, circuit_limit_pct, tick_size
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, cfg.effectiveFrom());
            ps.setBigDecimal(2, cfg.cncBrokerageRate());
            ps.setBigDecimal(3, cfg.misBrokerageRate());
            ps.setBigDecimal(4, cfg.misBrokerageCap());
            ps.setBigDecimal(5, cfg.sttDeliveryRate());
            ps.setBigDecimal(6, cfg.sttIntradaySellRate());
            ps.setBigDecimal(7, cfg.exchangeTxnNseRate());
            ps.setBigDecimal(8, cfg.exchangeTxnBseRate());
            ps.setBigDecimal(9, cfg.sebiTurnoverRate());
            ps.setBigDecimal(10, cfg.stampDutyCncBuyRate());
            ps.setBigDecimal(11, cfg.stampDutyMisBuyRate());
            ps.setBigDecimal(12, cfg.gstRate());
            ps.setBigDecimal(13, cfg.dpChargeCncSell());
            ps.setBigDecimal(14, cfg.stcgTaxRate());
            ps.setBigDecimal(15, cfg.ltcgTaxRate());
            ps.setBigDecimal(16, cfg.ltcgExemption());
            ps.setBigDecimal(17, cfg.circuitLimitPct());
            ps.setBigDecimal(18, cfg.tickSize());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                long id = keys.next() ? keys.getLong(1) : 0L;
                return new MarketRulesConfig(
                        id, cfg.effectiveFrom(), cfg.cncBrokerageRate(), cfg.misBrokerageRate(),
                        cfg.misBrokerageCap(), cfg.sttDeliveryRate(), cfg.sttIntradaySellRate(),
                        cfg.exchangeTxnNseRate(), cfg.exchangeTxnBseRate(), cfg.sebiTurnoverRate(),
                        cfg.stampDutyCncBuyRate(), cfg.stampDutyMisBuyRate(), cfg.gstRate(),
                        cfg.dpChargeCncSell(), cfg.stcgTaxRate(), cfg.ltcgTaxRate(), cfg.ltcgExemption(),
                        cfg.circuitLimitPct(), cfg.tickSize()
                );
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed saving market rule revision", ex);
        }
    }

    public String getHolidayDescription(LocalDate dateIst) {
        if (dateIst == null) return null;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT description FROM nse_holidays WHERE holiday_date = ?")) {
            ps.setString(1, dateIst.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException ex) {
            return null;
        }
    }

    public List<NseHoliday> listHolidays() throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT holiday_date, description FROM nse_holidays ORDER BY holiday_date ASC");
             ResultSet rs = ps.executeQuery()) {
            List<NseHoliday> list = new ArrayList<>();
            while (rs.next()) {
                list.add(new NseHoliday(rs.getString(1), rs.getString(2)));
            }
            return list;
        } catch (SQLException ex) {
            throw new PersistenceException("Failed fetching NSE holidays", ex);
        }
    }

    public void upsertHoliday(String holidayDate, String description) throws PersistenceException {
        String sql = db.isPostgres()
                ? "INSERT INTO nse_holidays (holiday_date, description) VALUES (?, ?) ON CONFLICT (holiday_date) DO UPDATE SET description = EXCLUDED.description"
                : "MERGE INTO nse_holidays (holiday_date, description) KEY (holiday_date) VALUES (?, ?)";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, holidayDate.trim());
            ps.setString(2, description.trim());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed updating NSE holiday calendar", ex);
        }
    }

    public void deleteHoliday(String holidayDate) throws PersistenceException {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM nse_holidays WHERE holiday_date = ?")) {
            ps.setString(1, holidayDate.trim());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new PersistenceException("Failed removing NSE holiday", ex);
        }
    }

    public void insertMfLot(Connection conn, long userId, String schemeCode, String schemeName, String category,
                            BigDecimal units, BigDecimal nav, Instant acquiredAt) throws SQLException {
        String sql = """
                INSERT INTO mf_tax_lots (user_id, scheme_code, scheme_name, category, original_units, remaining_units, cost_per_unit, acquired_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            ps.setString(3, schemeName);
            ps.setString(4, category);
            ps.setBigDecimal(5, units);
            ps.setBigDecimal(6, units);
            ps.setBigDecimal(7, nav);
            ps.setObject(8, DatabaseManager.toUtcOffset(acquiredAt));
            ps.executeUpdate();
        }
    }

    public List<MfTaxLotRow> findOpenMfLotsFifo(Connection conn, long userId, String schemeCode) throws SQLException {
        String sql = """
                SELECT id, user_id, scheme_code, scheme_name, category, original_units, remaining_units, cost_per_unit, acquired_at
                FROM mf_tax_lots WHERE user_id = ? AND scheme_code = ? AND remaining_units > 0
                ORDER BY acquired_at ASC, id ASC
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            try (ResultSet rs = ps.executeQuery()) {
                List<MfTaxLotRow> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new MfTaxLotRow(
                            rs.getLong("id"), rs.getLong("user_id"), rs.getString("scheme_code"),
                            rs.getString("scheme_name"), rs.getString("category"),
                            rs.getBigDecimal("original_units"), rs.getBigDecimal("remaining_units"),
                            rs.getBigDecimal("cost_per_unit"), DatabaseManager.readInstant(rs, "acquired_at")
                    ));
                }
                return rows;
            }
        }
    }

    public void updateMfLotRemaining(Connection conn, long lotId, BigDecimal remainingUnits) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE mf_tax_lots SET remaining_units = ? WHERE id = ?")) {
            ps.setBigDecimal(1, remainingUnits);
            ps.setLong(2, lotId);
            ps.executeUpdate();
        }
    }

    public void insertMfCapitalGain(Connection conn, long userId, String schemeCode, String schemeName,
                                    BigDecimal unitsSold, Instant buyDate, Instant sellDate, long holdingDays,
                                    String category, BigDecimal buyVal, BigDecimal sellVal, BigDecimal gain)
            throws SQLException {
        String sql = """
                INSERT INTO mf_capital_gains (user_id, scheme_code, scheme_name, units_sold, buy_date, sell_date,
                                              holding_days, tax_category, buy_value, sell_value, gain_or_loss)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, schemeCode);
            ps.setString(3, schemeName);
            ps.setBigDecimal(4, unitsSold);
            ps.setObject(5, DatabaseManager.toUtcOffset(buyDate));
            ps.setObject(6, DatabaseManager.toUtcOffset(sellDate));
            ps.setLong(7, holdingDays);
            ps.setString(8, category);
            ps.setBigDecimal(9, buyVal);
            ps.setBigDecimal(10, sellVal);
            ps.setBigDecimal(11, gain);
            ps.executeUpdate();
        }
    }

    public List<TaxPnlReport.TaxMatchEntry> findMfCapitalGainsByUser(long userId) throws PersistenceException {
        String sql = """
                SELECT scheme_code, units_sold, buy_date, sell_date, holding_days, tax_category, buy_value, sell_value, gain_or_loss
                FROM mf_capital_gains WHERE user_id = ? ORDER BY sell_date ASC, id ASC
                """;
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                List<TaxPnlReport.TaxMatchEntry> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new TaxPnlReport.TaxMatchEntry(
                            "MF:" + rs.getString("scheme_code"),
                            rs.getBigDecimal("units_sold").intValue(),
                            DatabaseManager.readInstant(rs, "buy_date"),
                            DatabaseManager.readInstant(rs, "sell_date"),
                            rs.getLong("holding_days"),
                            rs.getString("tax_category"),
                            rs.getBigDecimal("buy_value"),
                            rs.getBigDecimal("sell_value"),
                            rs.getBigDecimal("gain_or_loss")
                    ));
                }
                return out;
            }
        } catch (SQLException ex) {
            throw new PersistenceException("Failed loading mutual fund capital gains", ex);
        }
    }

    private static MarketRulesConfig mapRuleRow(ResultSet rs) throws SQLException {
        return new MarketRulesConfig(
                rs.getLong("id"),
                rs.getString("effective_from"),
                rs.getBigDecimal("cnc_brokerage_rate"),
                rs.getBigDecimal("mis_brokerage_rate"),
                rs.getBigDecimal("mis_brokerage_cap"),
                rs.getBigDecimal("stt_delivery_rate"),
                rs.getBigDecimal("stt_intraday_sell_rate"),
                rs.getBigDecimal("exchange_txn_nse_rate"),
                rs.getBigDecimal("exchange_txn_bse_rate"),
                rs.getBigDecimal("sebi_turnover_rate"),
                rs.getBigDecimal("stamp_duty_cnc_buy_rate"),
                rs.getBigDecimal("stamp_duty_mis_buy_rate"),
                rs.getBigDecimal("gst_rate"),
                rs.getBigDecimal("dp_charge_cnc_sell"),
                rs.getBigDecimal("stcg_tax_rate"),
                rs.getBigDecimal("ltcg_tax_rate"),
                rs.getBigDecimal("ltcg_exemption"),
                rs.getBigDecimal("circuit_limit_pct"),
                rs.getBigDecimal("tick_size")
        );
    }
}

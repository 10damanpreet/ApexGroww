import {
  Clock,
  Download,
  Edit3,
  FileCheck2,
  FileSpreadsheet,
  FileText,
  History,
  ReceiptText,
  SquareCheckBig,
  XCircle,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from '../api';
import type { PortfolioSummary, StockSnapshot, TaxPnlReport, TransactionRecord } from '../types';
import { cleanTicker, formatDateTime, formatMoney, formatPercent, formatSignedMoney } from '../utils/format';

interface StatementsAndOrdersViewProps {
  userId: number;
  portfolio: PortfolioSummary | null;
  transactions: TransactionRecord[];
  stocks: StockSnapshot[];
  onCancelOrder: (orderId: number) => Promise<void>;
  onModifyOrder: (orderId: number, quantity: number, limitPrice: number | null) => Promise<void>;
  onExecuteAmoQueue: () => Promise<TransactionRecord[]>;
  onSquareOffMis: () => Promise<TransactionRecord[]>;
  onDownloadStatement: (params: {
    format: 'pdf' | 'xlsx' | 'csv' | 'json';
    period: 'month' | 'year' | 'all';
    year?: number;
    month?: number;
  }) => Promise<{ fileName: string; savedPath: string }>;
}

const MONTHS = [
  'January', 'February', 'March', 'April', 'May', 'June',
  'July', 'August', 'September', 'October', 'November', 'December',
];

export function StatementsAndOrdersView({
  userId,
  portfolio,
  transactions,
  stocks,
  onCancelOrder,
  onModifyOrder,
  onExecuteAmoQueue,
  onSquareOffMis,
  onDownloadStatement,
}: StatementsAndOrdersViewProps) {
  const now = new Date();
  const [period, setPeriod] = useState<'month' | 'year' | 'all'>('month');
  const [selectedYear, setSelectedYear] = useState<number>(now.getFullYear());
  const [selectedMonth, setSelectedMonth] = useState<number>(now.getMonth() + 1);
  const [downloading, setDownloading] = useState<string | null>(null);
  const [downloadMsg, setDownloadMsg] = useState<string | null>(null);
  const [downloadErr, setDownloadErr] = useState<string | null>(null);

  const [symbolFilter, setSymbolFilter] = useState('ALL');
  const [statusFilter, setStatusFilter] = useState('ALL');

  // FIFO Tax P&L State
  const [taxFy, setTaxFy] = useState('CURRENT');
  const [taxReport, setTaxReport] = useState<TaxPnlReport | null>(null);
  const [taxLoading, setTaxLoading] = useState(false);

  // Order Modification State
  const [editingOrder, setEditingOrder] = useState<TransactionRecord | null>(null);
  const [modQty, setModQty] = useState('');
  const [modPrice, setModPrice] = useState('');
  const [modErr, setModErr] = useState<string | null>(null);
  const [orderActionMsg, setOrderActionMsg] = useState<string | null>(null);

  const loadTaxReport = useCallback(async () => {
    setTaxLoading(true);
    try {
      const rep = await api.getTaxPnl(userId, taxFy);
      setTaxReport(rep);
    } catch {
      // Ignore
    } finally {
      setTaxLoading(false);
    }
  }, [userId, taxFy]);

  useEffect(() => {
    void loadTaxReport();
  }, [loadTaxReport, transactions.length]);

  const years = useMemo(() => {
    const base = new Set<number>([now.getFullYear(), now.getFullYear() - 1, 2026, 2025]);
    return Array.from(base).sort((a, b) => b - a);
  }, []);

  const isCorporateActionNote = (note?: string | null): boolean => {
    const upper = (note ?? '').trim().toUpperCase();
    return upper.startsWith('DIVIDEND') || upper.startsWith('SPLIT:') || upper.startsWith('BONUS:');
  };

  const periodPreview = useMemo(() => {
    const matching = transactions.filter((tx) => {
      if (period === 'all') return true;
      const d = new Date(tx.timestamp);
      if (period === 'year') return d.getFullYear() === selectedYear;
      return d.getFullYear() === selectedYear && d.getMonth() + 1 === selectedMonth;
    });
    let buys = 0;
    let sells = 0;
    let realized = 0;
    let charges = 0;
    let filled = 0;
    for (const tx of matching) {
      if (tx.status === 'FILLED') {
        filled++;
        if (!isCorporateActionNote(tx.note)) {
          if (tx.side === 'BUY') buys += tx.totalAmount;
          else sells += tx.totalAmount;
        }
        realized += tx.realizedPnl;
        charges += tx.charges?.totalCharges ?? 0;
      }
    }
    return { count: matching.length, filled, buys, sells, realized, charges };
  }, [transactions, period, selectedYear, selectedMonth]);

  const filteredTx = transactions.filter((tx) => {
    const symOk = symbolFilter === 'ALL' || tx.symbol === symbolFilter;
    const statusOk = statusFilter === 'ALL' || tx.status === statusFilter;
    return symOk && statusOk;
  });

  async function handleDownload(format: 'pdf' | 'xlsx' | 'csv' | 'json') {
    setDownloadErr(null);
    setDownloadMsg(null);
    setDownloading(format);
    try {
      const res = await onDownloadStatement({
        format,
        period,
        year: selectedYear,
        month: selectedMonth,
      });
      setDownloadMsg(`Downloaded ${res.fileName} (archived at ${res.savedPath})`);
    } catch (err) {
      setDownloadErr(err instanceof Error ? err.message : 'Statement export failed');
    } finally {
      setDownloading(null);
    }
  }

  async function handleSaveModify(e: React.FormEvent) {
    e.preventDefault();
    if (!editingOrder) return;
    setModErr(null);
    try {
      await onModifyOrder(
        editingOrder.id,
        Number(modQty),
        modPrice.trim() ? Number(modPrice) : null
      );
      setOrderActionMsg(`Modified pending order #${editingOrder.id} successfully.`);
      setEditingOrder(null);
    } catch (err) {
      setModErr(err instanceof Error ? err.message : 'Failed modifying order');
    }
  }

  const pendingOrders = portfolio?.pendingOrders ?? [];

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      {/* FIFO STCG / LTCG Tax P&L Statement */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <ReceiptText size={16} color="#00b386" /> FIFO Tax P&amp;L Report (STCG / LTCG &amp; Charges)
          </div>
          <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
            <select
              aria-label="Tax Financial Year"
              className="select"
              style={{ width: 145 }}
              value={taxFy}
              onChange={(e) => setTaxFy(e.target.value)}
            >
              <option value="CURRENT">Current FY</option>
              <option value="FY 2026-27">FY 2026-27</option>
              <option value="FY 2025-26">FY 2025-26</option>
              <option value="ALL">All Financial Years</option>
            </select>
            <button
              className="btn btn-sm btn-primary"
              disabled={downloading !== null}
              onClick={async () => {
                setDownloading('tax-pdf');
                setDownloadErr(null);
                try {
                  const res = await api.downloadTaxPnlPdf(userId, taxFy);
                  setDownloadMsg(`Downloaded ${res.fileName} (archived at ${res.savedPath})`);
                } catch (err) {
                  setDownloadErr(err instanceof Error ? err.message : 'Tax P&L PDF export failed');
                } finally {
                  setDownloading(null);
                }
              }}
            >
              <FileText size={13} />
              {downloading === 'tax-pdf' ? 'Exporting...' : 'Download Tax P&L PDF'}
            </button>
          </div>
        </div>

        <div className="panel-body">
          {taxReport ? (
            <>
              <div className="groww-summary-card" style={{ marginBottom: 14, padding: 14 }}>
                <div>
                  <div className="groww-metric-label">Equity STCG / LTCG</div>
                  <div className={`groww-metric-value mono ${(taxReport.stcgProfit + taxReport.ltcgProfit) >= 0 ? 'up-text' : 'down-text'}`} style={{ fontSize: 16 }}>
                    {formatSignedMoney(taxReport.stcgProfit)} / {formatSignedMoney(taxReport.ltcgProfit)}
                  </div>
                  <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                    Eq Tax (111A/112A): {formatMoney(taxReport.estimatedStcgTax + taxReport.estimatedLtcgTax)}
                  </div>
                </div>
                <div>
                  <div className="groww-metric-label">Mutual Fund STCG / LTCG</div>
                  <div className={`groww-metric-value mono ${((taxReport.mfStcgProfit ?? 0) + (taxReport.mfLtcgProfit ?? 0)) >= 0 ? 'up-text' : 'down-text'}`} style={{ fontSize: 16 }}>
                    {formatSignedMoney(taxReport.mfStcgProfit ?? 0)} / {formatSignedMoney(taxReport.mfLtcgProfit ?? 0)}
                  </div>
                  <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                    Est. MF Cap Gains Tax: {formatMoney(taxReport.estimatedMfTax ?? 0)}
                  </div>
                </div>
                <div>
                  <div className="groww-metric-label">Intraday MIS + Dividends</div>
                  <div className="groww-metric-value mono" style={{ fontSize: 16 }}>
                    {formatSignedMoney(taxReport.intradaySpeculativePnl)}
                  </div>
                  <div className="mono up-text" style={{ fontSize: 11 }}>
                    Dividends: {formatMoney(taxReport.dividendIncome)}
                  </div>
                </div>
                <div>
                  <div className="groww-metric-label">Statutory Taxes &amp; Fees</div>
                  <div className="groww-metric-value mono" style={{ fontSize: 16 }}>
                    {formatMoney(taxReport.totalChargesPaid)}
                  </div>
                  <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                    XIRR {formatPercent(taxReport.xirrPercent)} vs NIFTY {formatPercent(taxReport.benchmarkNiftyPercent)}
                  </div>
                </div>
              </div>

              {(taxReport.entries.length > 0 || (taxReport.mfEntries?.length ?? 0) > 0) && (
                <div className="table-wrap" style={{ maxHeight: 240, overflowY: 'auto' }}>
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>Symbol / Scheme</th>
                        <th>Qty</th>
                        <th>Buy Date</th>
                        <th>Sell Date</th>
                        <th>Days Held</th>
                        <th>Bucket</th>
                        <th>Buy Cost (incl. Fees)</th>
                        <th>Net Sale</th>
                        <th>Taxable Gain/Loss</th>
                      </tr>
                    </thead>
                    <tbody>
                      {[...taxReport.entries, ...(taxReport.mfEntries ?? [])].map((entry, idx) => (
                        <tr key={`${entry.symbol}-${idx}`}>
                          <td style={{ fontWeight: 700 }}>{entry.symbol.startsWith('MF:') ? entry.symbol : cleanTicker(entry.symbol)}</td>
                          <td className="mono">{entry.quantity}</td>
                          <td className="mono" style={{ fontSize: 11 }}>{formatDateTime(entry.buyDate)}</td>
                          <td className="mono" style={{ fontSize: 11 }}>{formatDateTime(entry.sellDate)}</td>
                          <td className="mono">{entry.holdingDays}d</td>
                          <td>
                            <span className={`badge ${entry.category.includes('LTCG') ? 'badge-up' : 'badge-warn'}`}>
                              {entry.category}
                            </span>
                          </td>
                          <td className="mono">{formatMoney(entry.buyValueWithCharges)}</td>
                          <td className="mono">{formatMoney(entry.sellValueNetOfCharges)}</td>
                          <td className={`mono ${entry.gainOrLoss >= 0 ? 'up-text' : 'down-text'}`} style={{ fontWeight: 700 }}>
                            {formatSignedMoney(entry.gainOrLoss)}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          ) : (
            <div style={{ color: 'var(--text-muted)', fontSize: 12.5 }}>
              {taxLoading ? 'Computing FIFO capital gains lots...' : 'Place CNC buy & sell trades to view FIFO Tax P&L matches.'}
            </div>
          )}
        </div>
      </section>

      {/* Groww Monthly / Yearly Statement Generator (PDF & Excel) */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <FileSpreadsheet size={16} color="#00b386" /> Account &amp; P&amp;L Statement Generator (PDF / Excel)
          </div>
          <span className="badge badge-up">Official Broker Format</span>
        </div>

        <div className="panel-body">
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))',
              gap: 12,
              alignItems: 'end',
              marginBottom: 14,
            }}
          >
            <div>
              <div className="stat-cell-label" style={{ marginBottom: 5 }}>Statement Period</div>
              <div className="control-group" style={{ width: '100%' }}>
                {(['month', 'year', 'all'] as const).map((p) => (
                  <button
                    key={p}
                    type="button"
                    className={`btn btn-sm btn-ghost ${period === p ? 'active' : ''}`}
                    style={{ flex: 1 }}
                    onClick={() => setPeriod(p)}
                  >
                    {p === 'month' ? 'Monthly' : p === 'year' ? 'Yearly' : 'All Time'}
                  </button>
                ))}
              </div>
            </div>

            {period !== 'all' && (
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 5 }}>Year</div>
                <select
                  aria-label="Statement Year"
                  className="select"
                  value={selectedYear}
                  onChange={(e) => setSelectedYear(Number(e.target.value))}
                >
                  {years.map((y) => (
                    <option key={y} value={y}>
                      {y}
                    </option>
                  ))}
                </select>
              </label>
            )}

            {period === 'month' && (
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 5 }}>Month</div>
                <select
                  aria-label="Statement Month"
                  className="select"
                  value={selectedMonth}
                  onChange={(e) => setSelectedMonth(Number(e.target.value))}
                >
                  {MONTHS.map((name, i) => (
                    <option key={name} value={i + 1}>
                      {name}
                    </option>
                  ))}
                </select>
              </label>
            )}
          </div>

          <div className="groww-summary-card" style={{ marginBottom: 14, padding: 14 }}>
            <div>
              <div className="groww-metric-label">Period Trades (Filled / Total)</div>
              <div className="groww-metric-value mono" style={{ fontSize: 16 }}>
                {periodPreview.filled} / {periodPreview.count}
              </div>
            </div>
            <div>
              <div className="groww-metric-label">Period Buy / Sell Volume</div>
              <div className="groww-metric-value mono" style={{ fontSize: 14 }}>
                {formatMoney(periodPreview.buys)} / {formatMoney(periodPreview.sells)}
              </div>
            </div>
            <div>
              <div className="groww-metric-label">Statutory Charges Paid</div>
              <div className="groww-metric-value mono" style={{ fontSize: 16 }}>
                {formatMoney(periodPreview.charges)}
              </div>
            </div>
            <div>
              <div className="groww-metric-label">Period Net Realized P&amp;L</div>
              <div
                className={`groww-metric-value mono ${periodPreview.realized >= 0 ? 'up-text' : 'down-text'}`}
                style={{ fontSize: 16 }}
              >
                {formatSignedMoney(periodPreview.realized)}
              </div>
            </div>
          </div>

          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button className="btn btn-down" disabled={downloading !== null} onClick={() => void handleDownload('pdf')}>
              <FileText size={14} />
              {downloading === 'pdf' ? 'Generating PDF...' : 'Download PDF Statement (.pdf)'}
            </button>
            <button className="btn btn-up" disabled={downloading !== null} onClick={() => void handleDownload('xlsx')}>
              <FileSpreadsheet size={14} />
              {downloading === 'xlsx' ? 'Generating Excel...' : 'Download Excel Statement (.xlsx)'}
            </button>
            <button className="btn" disabled={downloading !== null} onClick={() => void handleDownload('csv')}>
              <Download size={14} /> CSV
            </button>
            <button className="btn" disabled={downloading !== null} onClick={() => void handleDownload('json')}>
              <Download size={14} /> JSON
            </button>
          </div>

          {downloadErr && <div className="alert-error">{downloadErr}</div>}
          {downloadMsg && <div className="alert-success">{downloadMsg}</div>}
        </div>
      </section>

      {/* Open Limit, GTT/SL & Advance AMO Orders + Modify / Square-Off MIS */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <Clock size={15} /> Open Limit / GTT &amp; Advance AMO Orders ({pendingOrders.length})
          </div>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button
              className="btn btn-sm"
              onClick={async () => {
                const res = await onSquareOffMis();
                setOrderActionMsg(
                  res.length > 0
                    ? `Auto-squared off ${res.length} open Intraday (MIS) position(s).`
                    : 'No open Intraday (MIS) positions require square-off right now.'
                );
              }}
              title="Trigger 3:15 PM IST Intraday MIS auto square-off now"
            >
              <SquareCheckBig size={13} /> Square Off MIS Positions
            </button>
            {pendingOrders.some((o) => o.orderType === 'AMO') && (
              <button
                className="btn btn-sm btn-primary"
                onClick={() => void onExecuteAmoQueue()}
                title="Simulate market open and execute queued AMO advance orders immediately"
              >
                Execute Queued AMO Orders
              </button>
            )}
          </div>
        </div>
        <div className="panel-body" style={{ paddingTop: orderActionMsg || editingOrder ? 12 : 0 }}>
          {orderActionMsg && <div className="alert-success" style={{ marginBottom: 10 }}>{orderActionMsg}</div>}

          {editingOrder && (
            <form
              onSubmit={handleSaveModify}
              style={{
                display: 'flex',
                gap: 10,
                flexWrap: 'wrap',
                alignItems: 'end',
                padding: 12,
                background: 'var(--brand-soft)',
                border: '1px solid var(--up-border)',
                borderRadius: 10,
                marginBottom: 12,
              }}
            >
              <div style={{ fontWeight: 700, alignSelf: 'center' }}>
                Modify #{editingOrder.id} ({cleanTicker(editingOrder.symbol)})
              </div>
              <label>
                <div className="stat-cell-label">New Qty</div>
                <input
                  className="input mono"
                  style={{ width: 100 }}
                  type="number"
                  min="1"
                  required
                  value={modQty}
                  onChange={(e) => setModQty(e.target.value)}
                />
              </label>
              <label>
                <div className="stat-cell-label">New Target Price (₹0.05 tick)</div>
                <input
                  className="input mono"
                  style={{ width: 140 }}
                  type="number"
                  step="0.05"
                  min="0.05"
                  value={modPrice}
                  onChange={(e) => setModPrice(e.target.value)}
                />
              </label>
              <button type="submit" className="btn btn-primary">Save Modification</button>
              <button type="button" className="btn" onClick={() => setEditingOrder(null)}>Cancel Edit</button>
              {modErr && <div className="alert-error" style={{ width: '100%' }}>{modErr}</div>}
            </form>
          )}
        </div>

        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>Order ID</th>
                <th>Stock</th>
                <th>Order / Product / Validity</th>
                <th>Qty</th>
                <th>Target / Trigger</th>
                <th>Live Price</th>
                <th>Status</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {pendingOrders.map((ord) => {
                const live = stocks.find((s) => s.symbol === ord.symbol)?.currentPrice;
                return (
                  <tr key={ord.id}>
                    <td className="mono">#{ord.id}</td>
                    <td style={{ fontWeight: 700 }}>{cleanTicker(ord.symbol)}</td>
                    <td>
                      <span className={`badge ${ord.side === 'BUY' ? 'badge-up' : 'badge-down'}`}>
                        {ord.side} {ord.orderType}
                      </span>{' '}
                      <span className="badge badge-neutral" style={{ fontSize: 10 }}>
                        {ord.productType ?? 'CNC'} · {ord.validity ?? 'DAY'}
                      </span>
                    </td>
                    <td className="mono">{ord.quantity}</td>
                    <td className="mono">{ord.limitPrice ? formatMoney(ord.limitPrice) : 'At Market Open'}</td>
                    <td className="mono">{live ? formatMoney(live) : '-'}</td>
                    <td>
                      <span className="badge badge-warn">{ord.status}</span>
                    </td>
                    <td>
                      <div style={{ display: 'flex', gap: 6 }}>
                        <button
                          className="btn btn-sm"
                          onClick={() => {
                            setEditingOrder(ord);
                            setModQty(String(ord.quantity));
                            setModPrice(ord.limitPrice ? ord.limitPrice.toFixed(2) : '');
                            setModErr(null);
                          }}
                        >
                          <Edit3 size={12} /> Modify
                        </button>
                        <button className="btn btn-sm btn-down" onClick={() => void onCancelOrder(ord.id)}>
                          <XCircle size={12} /> Cancel
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
              {pendingOrders.length === 0 && (
                <tr>
                  <td colSpan={8} style={{ textAlign: 'center', padding: 20, color: 'var(--text-muted)' }}>
                    No pending Limit, GTT/Stop-Loss, or Advance AMO orders.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </section>

      {/* Complete Transaction Ledger with Statutory Charges & Contract Note PDF */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <History size={15} /> Complete Order Ledger &amp; Contract Notes ({filteredTx.length})
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            <select
              aria-label="Filter Ledger Symbol"
              className="select"
              style={{ width: 'auto' }}
              value={symbolFilter}
              onChange={(e) => setSymbolFilter(e.target.value)}
            >
              <option value="ALL">All Stocks</option>
              {stocks.map((s) => (
                <option key={s.symbol} value={s.symbol}>
                  {cleanTicker(s.symbol)}
                </option>
              ))}
            </select>
            <select
              aria-label="Filter Ledger Status"
              className="select"
              style={{ width: 'auto' }}
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value)}
            >
              <option value="ALL">All Statuses</option>
              <option value="FILLED">FILLED</option>
              <option value="PENDING">PENDING</option>
              <option value="REJECTED">REJECTED</option>
              <option value="CANCELLED">CANCELLED</option>
            </select>
          </div>
        </div>

        <div className="table-wrap" style={{ maxHeight: 420, overflowY: 'auto' }}>
          <table className="data-table compact-table">
            <thead>
              <tr>
                <th>ID &amp; Time</th>
                <th>Stock</th>
                <th>Order / Prod</th>
                <th>Qty @ Price</th>
                <th>Gross (Fees)</th>
                <th>Net Cash</th>
                <th>Realized P&amp;L</th>
                <th>Status</th>
                <th>Contract Note</th>
              </tr>
            </thead>
            <tbody>
              {filteredTx.map((tx) => (
                <tr key={tx.id} title={tx.note}>
                  <td>
                    <div className="mono" style={{ fontWeight: 700 }}>#{tx.id}</div>
                    <div className="mono" style={{ fontSize: 10.5, color: 'var(--text-muted)' }}>
                      {formatDateTime(tx.timestamp)}
                    </div>
                  </td>
                  <td style={{ fontWeight: 700 }}>{cleanTicker(tx.symbol)}</td>
                  <td>
                    <span className={`badge ${tx.side === 'BUY' ? 'badge-up' : 'badge-down'}`}>
                      {tx.side} {tx.orderType}
                    </span>{' '}
                    <span className="badge badge-neutral" style={{ fontSize: 10 }}>
                      {tx.productType ?? 'CNC'}
                    </span>
                  </td>
                  <td className="mono">
                    {tx.quantity} @ {tx.executedPrice !== null ? formatMoney(tx.executedPrice) : formatMoney(tx.limitPrice)}
                  </td>
                  <td className="mono">
                    {formatMoney(tx.totalAmount)}{' '}
                    {tx.charges && tx.charges.totalCharges > 0 && (
                      <span style={{ fontSize: 10.5, color: 'var(--text-muted)' }}>
                        (₹{tx.charges.totalCharges.toFixed(2)})
                      </span>
                    )}
                  </td>
                  <td className="mono" style={{ fontWeight: 700 }}>
                    {formatMoney(tx.netAmount ?? tx.totalAmount)}
                  </td>
                  <td
                    className={`mono ${
                      tx.realizedPnl > 0 ? 'up-text' : tx.realizedPnl < 0 ? 'down-text' : ''
                    }`}
                  >
                    {formatSignedMoney(tx.realizedPnl)}
                  </td>
                  <td>
                    <span
                      className={`badge ${
                        tx.status === 'FILLED'
                          ? 'badge-up'
                          : tx.status === 'PENDING'
                            ? 'badge-warn'
                            : 'badge-down'
                      }`}
                    >
                      {tx.status}
                    </span>
                  </td>
                  <td>
                    {tx.status === 'FILLED' && tx.quantity > 0 && !isCorporateActionNote(tx.note) ? (
                      <button
                        className="btn btn-sm"
                        title="Download official NSE/BSE Contract Note PDF for this trade"
                        onClick={async () => {
                          try {
                            const res = await api.downloadContractNotePdf(tx.id);
                            setDownloadMsg(`Downloaded Contract Note ${res.fileName}`);
                          } catch (err) {
                            setDownloadErr(err instanceof Error ? err.message : 'Contract note failed');
                          }
                        }}
                      >
                        <FileCheck2 size={12} color="#00b386" /> PDF
                      </button>
                    ) : (
                      <span style={{ color: 'var(--text-muted)', fontSize: 11 }}>-</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  );
}

import { ArrowDownRight, ArrowUpRight, Bell, Briefcase, FileSpreadsheet, FileText, Plus, Sparkles, Trash2, Upload } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import type {
  ChartRange,
  ExternalHolding,
  MutualFundHolding,
  PortfolioAiInsights,
  PortfolioHistoryPoint,
  PortfolioSummary,
  PriceAlert,
  StockSnapshot,
} from '../types';
import { cleanTicker, formatDateTime, formatMoney, formatPercent, formatSignedMoney } from '../utils/format';
import { InvestmentChart } from './InvestmentChart';

interface HoldingsViewProps {
  userId: number;
  portfolio: PortfolioSummary | null;
  mfHoldings: MutualFundHolding[];
  stocks: StockSnapshot[];
  investmentHistory: PortfolioHistoryPoint[];
  chartRange: ChartRange;
  theme: 'light' | 'dark';
  chartLoading: boolean;
  onChangeRange: (range: ChartRange) => void;
  onTradeStock: (symbol: string) => void;
  onSetGttStopLoss: (symbol: string) => void;
  onQuickSellAll: (symbol: string, quantity: number) => Promise<void>;
  onOpenStatements: () => void;
  onOpenMutualFunds: () => void;
}

const ALLOC_COLORS = ['#00b386', '#5367ff', '#f59e0b', '#ec4899', '#0ea5e9', '#8b5cf6', '#14b8a6'];

export function HoldingsView({
  userId,
  portfolio,
  mfHoldings,
  stocks,
  investmentHistory,
  chartRange,
  theme,
  chartLoading,
  onChangeRange,
  onTradeStock,
  onSetGttStopLoss,
  onQuickSellAll,
  onOpenStatements,
  onOpenMutualFunds,
}: HoldingsViewProps) {
  const [aiInsights, setAiInsights] = useState<PortfolioAiInsights | null>(null);
  const [aiLoading, setAiLoading] = useState(false);

  const [extHoldings, setExtHoldings] = useState<ExternalHolding[]>([]);
  const [showExtForm, setShowExtForm] = useState(false);
  const [showExtCsv, setShowExtCsv] = useState(false);
  const [extSym, setExtSym] = useState('RELIANCE.NS');
  const [extBroker, setExtBroker] = useState('Zerodha Kite');
  const [extQty, setExtQty] = useState('10');
  const [extAvg, setExtAvg] = useState('1320');
  const [extCsvText, setExtCsvText] = useState('symbol,quantity,avgBuyPrice,broker\nTCS.NS,5,3820.00,Zerodha Kite\nINFY.NS,8,1490.00,Groww');
  const [extMsg, setExtMsg] = useState<string | null>(null);

  const [alerts, setAlerts] = useState<PriceAlert[]>([]);
  const [alertSym, setAlertSym] = useState('RELIANCE.NS');
  const [alertCond, setAlertCond] = useState<'ABOVE' | 'BELOW' | 'PCT_CHANGE'>('ABOVE');
  const [alertTarget, setAlertTarget] = useState('1500');

  const loadTrackerAndAlerts = useCallback(async () => {
    try {
      const [ext, al] = await Promise.all([api.getExternalHoldings(userId), api.getPriceAlerts(userId)]);
      setExtHoldings(ext);
      setAlerts(al);
    } catch {
      // Ignore
    }
  }, [userId]);

  useEffect(() => {
    void loadTrackerAndAlerts();
  }, [loadTrackerAndAlerts]);

  const positions = portfolio?.positions ?? [];
  const totalReturnsUp = (portfolio?.totalUnrealizedPnl ?? 0) >= 0;
  const dayUp = (portfolio?.dayChangeValue ?? 0) >= 0;
  const realizedUp = (portfolio?.totalRealizedPnl ?? 0) >= 0;
  const investedTotal = portfolio?.investedValue ?? 0;

  const mfCurrentTotal = mfHoldings.reduce((s, h) => s + h.currentValue, 0);
  const mfInvestedTotal = mfHoldings.reduce((s, h) => s + h.investedAmount, 0);
  const mfReturns = mfCurrentTotal - mfInvestedTotal;

  const runAiPortfolioCheck = useCallback(async () => {
    setAiLoading(true);
    try {
      const res = await api.getPortfolioAi(userId);
      setAiInsights(res);
    } finally {
      setAiLoading(false);
    }
  }, [userId]);

  useEffect(() => {
    if (!aiInsights && !aiLoading && (positions.length > 0 || mfHoldings.length > 0)) {
      void runAiPortfolioCheck();
    }
  }, [aiInsights, aiLoading, positions.length, mfHoldings.length, runAiPortfolioCheck]);

  return (
    <div>
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 10,
          marginBottom: 14,
        }}
      >
        <div>
          <h2 style={{ margin: 0, fontSize: 19, fontWeight: 700 }}>
            Holdings ({positions.length} Stocks · {mfHoldings.length} Mutual Funds)
          </h2>
          <div style={{ fontSize: 12, color: 'var(--text-secondary)', marginTop: 2 }}>
            {portfolio?.user.displayName ?? 'Investor'} · Real-time valuation &amp; net profit/loss
          </div>
        </div>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button className="btn" onClick={() => void runAiPortfolioCheck()} disabled={aiLoading}>
            <Sparkles size={14} color="#00b386" />
            {aiLoading ? 'Analyzing Portfolio...' : 'AI Portfolio Health Check'}
          </button>
          <button className="btn btn-primary" onClick={onOpenStatements}>
            <FileText size={14} /> <FileSpreadsheet size={14} /> Download P&amp;L Statement
          </button>
        </div>
      </div>

      {/* Gemini AI Portfolio Review Card */}
      {aiInsights && (
        <div
          className="panel"
          style={{
            marginBottom: 16,
            borderColor: 'var(--up-border)',
            background: 'var(--brand-soft)',
          }}
        >
          <div className="panel-body">
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
              <div style={{ fontWeight: 700, display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                <Sparkles size={15} color="#00b386" /> AI Wealth &amp; Risk Check —{' '}
                <span className="up-text">{aiInsights.healthRating}</span>
              </div>
              <span className="badge badge-up">{aiInsights.modelUsed}</span>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(230px, 1fr))', gap: 10 }}>
              <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                <div className="stat-cell-label">Summary</div>
                <div style={{ fontSize: 12.5, marginTop: 4 }}>{aiInsights.summary}</div>
              </div>
              <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                <div className="stat-cell-label">Diversification</div>
                <div style={{ fontSize: 12.5, marginTop: 4 }}>{aiInsights.diversificationNotes}</div>
              </div>
              <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                <div className="stat-cell-label">Suggested Actions</div>
                <div style={{ fontSize: 12.5, marginTop: 4 }}>{aiInsights.actionSteps}</div>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* Authentic Groww Format Holdings Summary Strip */}
      <div className="groww-summary-card">
        <div>
          <div className="groww-metric-label">Stocks Current</div>
          <div className="groww-metric-value mono">{formatMoney(portfolio?.investedValue)}</div>
        </div>

        <div>
          <div className="groww-metric-label">Stocks Invested</div>
          <div className="groww-metric-value mono">{formatMoney(portfolio?.totalCostBasis)}</div>
        </div>

        <div>
          <div className="groww-metric-label">Stocks Net P&amp;L</div>
          <div className={`groww-metric-value mono ${totalReturnsUp ? 'up-text' : 'down-text'}`}>
            {formatSignedMoney(portfolio?.totalUnrealizedPnl)}{' '}
            <span style={{ fontSize: 13 }}>({formatPercent(portfolio?.totalUnrealizedPnlPercent)})</span>
          </div>
        </div>

        <div>
          <div className="groww-metric-label">1D Returns</div>
          <div className={`groww-metric-value mono ${dayUp ? 'up-text' : 'down-text'}`}>
            {formatSignedMoney(portfolio?.dayChangeValue)}{' '}
            <span style={{ fontSize: 13 }}>({formatPercent(portfolio?.dayChangePercent)})</span>
          </div>
        </div>

        <div>
          <div className="groww-metric-label">Mutual Funds Value</div>
          <div className="groww-metric-value mono">
            {formatMoney(mfCurrentTotal)}{' '}
            <span className={mfReturns >= 0 ? 'up-text' : 'down-text'} style={{ fontSize: 12.5 }}>
              ({formatSignedMoney(mfReturns)})
            </span>
          </div>
        </div>

        <div>
          <div className="groww-metric-label">Realized P&amp;L / Charges</div>
          <div className={`groww-metric-value mono ${realizedUp ? 'up-text' : 'down-text'}`} style={{ fontSize: 16 }}>
            {formatSignedMoney(portfolio?.totalRealizedPnl)}
          </div>
          <div className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)' }}>
            Fees Paid: {formatMoney(portfolio?.totalChargesPaid ?? 0)} · Cash {formatMoney(portfolio?.cashBalance)}
          </div>
        </div>

        <div>
          <div className="groww-metric-label">XIRR vs NIFTY 50</div>
          <div
            className={`groww-metric-value mono ${(portfolio?.xirrPercent ?? 0) >= 0 ? 'up-text' : 'down-text'}`}
            style={{ fontSize: 16 }}
          >
            {formatPercent(portfolio?.xirrPercent ?? 0)}
          </div>
          <div className="mono" style={{ fontSize: 11, color: 'var(--text-secondary)' }}>
            NIFTY {formatPercent(portfolio?.benchmarkNiftyPercent ?? 0)} · Alpha{' '}
            <strong className={(portfolio?.alphaPercent ?? 0) >= 0 ? 'up-text' : 'down-text'}>
              {formatPercent(portfolio?.alphaPercent ?? 0)}
            </strong>
          </div>
        </div>
      </div>

      {/* Groww Investment Growth Chart (TradingView Canvas) */}
      <InvestmentChart
        points={investmentHistory}
        range={chartRange}
        theme={theme}
        loading={chartLoading}
        liveCurrentValue={portfolio?.investedValue}
        liveInvestedValue={portfolio?.totalCostBasis}
        liveReturnsValue={portfolio?.totalUnrealizedPnl}
        liveReturnsPercent={portfolio?.totalUnrealizedPnlPercent}
        onChangeRange={onChangeRange}
      />

      {investedTotal > 0 && (
        <div className="panel" style={{ marginBottom: 16 }}>
          <div className="panel-body">
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                fontSize: 12,
                fontWeight: 600,
                marginBottom: 8,
              }}
            >
              <span>Equity Weightage Breakdown</span>
              <span className="mono" style={{ color: 'var(--text-secondary)' }}>
                Total Net Worth (Cash + Stocks + MF):{' '}
                {formatMoney((portfolio?.totalEquity ?? 0) + mfCurrentTotal)}
              </span>
            </div>
            <div className="alloc-bar">
              {positions.map((pos, idx) => {
                const pct = (pos.marketValue / investedTotal) * 100;
                return (
                  <div
                    key={pos.symbol}
                    title={`${cleanTicker(pos.symbol)}: ${pct.toFixed(1)}%`}
                    style={{
                      width: `${pct}%`,
                      background: ALLOC_COLORS[idx % ALLOC_COLORS.length],
                    }}
                  />
                );
              })}
            </div>
            <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', marginTop: 10 }}>
              {positions.map((pos, idx) => {
                const pct = (pos.marketValue / investedTotal) * 100;
                return (
                  <span key={pos.symbol} style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 11.5 }}>
                    <span
                      style={{
                        width: 9,
                        height: 9,
                        borderRadius: '50%',
                        background: ALLOC_COLORS[idx % ALLOC_COLORS.length],
                      }}
                    />
                    <strong>{cleanTicker(pos.symbol)}</strong>
                    <span className="mono" style={{ color: 'var(--text-secondary)' }}>
                      {pct.toFixed(1)}%
                    </span>
                  </span>
                );
              })}
            </div>
          </div>
        </div>
      )}

      {/* Equity Holdings Table */}
      <div className="panel" style={{ marginBottom: 16 }}>
        <div className="panel-header">
          <div className="panel-title">Stock Holdings Breakdown ({positions.length})</div>
          <span className="badge badge-neutral mono">Net Stocks: {formatMoney(portfolio?.investedValue)}</span>
        </div>
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>Company</th>
                <th>Market Price (1D %)</th>
                <th>Returns (%)</th>
                <th>Current (Invested)</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {positions.map((pos) => {
                const retUp = pos.unrealizedPnl >= 0;
                const liveStock = stocks.find((s) => s.symbol === pos.symbol);
                const stockDayPct = liveStock?.changePercent ?? 0;
                const stockDayUp = stockDayPct >= 0;
                return (
                  <tr key={pos.symbol}>
                    <td>
                      <button
                        className="btn btn-sm btn-ghost"
                        style={{ padding: 0, fontWeight: 700, fontSize: 13.5, color: 'var(--text-primary)' }}
                        onClick={() => onTradeStock(pos.symbol)}
                      >
                        {pos.companyName}
                      </button>
                      <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 2 }}>
                        {cleanTicker(pos.symbol)} · {pos.quantity} sh
                        {(pos.reservedQuantity ?? 0) > 0 ? ` (${pos.availableQuantity ?? pos.quantity} free, ${pos.reservedQuantity} blocked)` : ''} · Avg{' '}
                        {formatMoney(pos.averageCostBasis)}
                      </div>
                    </td>

                    <td>
                      <div className="mono" style={{ fontWeight: 600 }}>
                        {formatMoney(pos.currentPrice)}
                      </div>
                      <div className={`mono ${stockDayUp ? 'up-text' : 'down-text'}`} style={{ fontSize: 11 }}>
                        {formatSignedMoney(pos.dayChangeValue)} ({formatPercent(stockDayPct)})
                      </div>
                    </td>

                    <td>
                      <div
                        className={`mono ${retUp ? 'up-text' : 'down-text'}`}
                        style={{ fontWeight: 700, display: 'inline-flex', alignItems: 'center', gap: 3 }}
                      >
                        {retUp ? <ArrowUpRight size={13} /> : <ArrowDownRight size={13} />}
                        {formatSignedMoney(pos.unrealizedPnl)}
                      </div>
                      <div className={`mono ${retUp ? 'up-text' : 'down-text'}`} style={{ fontSize: 11 }}>
                        {formatPercent(pos.unrealizedPnlPercent)}
                      </div>
                    </td>

                    <td>
                      <div className="mono" style={{ fontWeight: 700 }}>
                        {formatMoney(pos.marketValue)}
                      </div>
                      <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                        ({formatMoney(pos.totalCost)})
                      </div>
                    </td>

                    <td>
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                        <button className="btn btn-sm btn-primary" onClick={() => onTradeStock(pos.symbol)}>
                          Buy / Sell
                        </button>
                        <button className="btn btn-sm" onClick={() => onSetGttStopLoss(pos.symbol)}>
                          Set GTT / SL
                        </button>
                        <button
                          className="btn btn-sm btn-down"
                          disabled={(pos.availableQuantity ?? pos.quantity) <= 0}
                          onClick={() => void onQuickSellAll(pos.symbol, pos.availableQuantity ?? pos.quantity)}
                        >
                          Exit ({pos.availableQuantity ?? pos.quantity})
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
              {positions.length === 0 && (
                <tr>
                  <td colSpan={5} style={{ textAlign: 'center', padding: 26, color: 'var(--text-muted)' }}>
                    No equity holdings yet. Explore Stocks to place your first BUY order.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Mutual Fund Holdings Summary */}
      <div className="panel">
        <div className="panel-header">
          <div className="panel-title">Mutual Funds &amp; SIP Holdings ({mfHoldings.length})</div>
          <button className="btn btn-sm btn-primary" onClick={onOpenMutualFunds}>
            Manage Mutual Funds &amp; SIPs
          </button>
        </div>
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>Scheme Name</th>
                <th>Units &amp; Avg NAV</th>
                <th>Live NAV</th>
                <th>Current (Invested)</th>
                <th>Returns</th>
              </tr>
            </thead>
            <tbody>
              {mfHoldings.map((h) => {
                const up = h.returnsAmount >= 0;
                return (
                  <tr key={h.schemeCode}>
                    <td>
                      <div style={{ fontWeight: 700 }}>{h.schemeName}</div>
                      <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>{h.category}</div>
                    </td>
                    <td className="mono">
                      {h.units.toFixed(4)} units · ₹{h.avgNav.toFixed(2)}
                    </td>
                    <td className="mono">₹{h.currentNav.toFixed(4)}</td>
                    <td className="mono">
                      <strong>{formatMoney(h.currentValue)}</strong>{' '}
                      <span style={{ color: 'var(--text-muted)', fontSize: 11 }}>({formatMoney(h.investedAmount)})</span>
                    </td>
                    <td className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 700 }}>
                      {formatSignedMoney(h.returnsAmount)} ({formatPercent(h.returnsPercent)})
                    </td>
                  </tr>
                );
              })}
              {mfHoldings.length === 0 && (
                <tr>
                  <td colSpan={5} style={{ textAlign: 'center', padding: 22, color: 'var(--text-muted)' }}>
                    No Mutual Fund units yet. Open &quot;Mutual Funds &amp; SIP&quot; to start a Monthly SIP!
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Track Real Portfolio Mode (External Broker Holdings without spending paper cash) */}
      <div className="panel" style={{ marginTop: 16 }}>
        <div className="panel-header">
          <div className="panel-title">
            <Briefcase size={15} color="#00b386" /> Track Real Portfolio — External Brokers ({extHoldings.length})
          </div>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            <button
              className="btn btn-sm"
              onClick={() => {
                setShowExtForm((v) => !v);
                setShowExtCsv(false);
              }}
            >
              <Plus size={12} /> Add External Stock
            </button>
            <button
              className="btn btn-sm btn-primary"
              onClick={() => {
                setShowExtCsv((v) => !v);
                setShowExtForm(false);
              }}
            >
              <Upload size={12} /> Import Zerodha/Broker CSV
            </button>
          </div>
        </div>
        <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {extMsg && <div className="alert-success">{extMsg}</div>}

          {showExtForm && (
            <form
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))',
                gap: 8,
                padding: 12,
                background: 'var(--bg-elevated)',
                borderRadius: 10,
                alignItems: 'end',
              }}
              onSubmit={async (e) => {
                e.preventDefault();
                await api.addExternalHolding({
                  userId,
                  symbol: extSym,
                  brokerName: extBroker,
                  quantity: Number(extQty),
                  avgBuyPrice: Number(extAvg),
                  buyDate: new Date().toISOString().slice(0, 10),
                });
                setShowExtForm(false);
                setExtMsg(`Added external holding ${cleanTicker(extSym)} (${extBroker})`);
                await loadTrackerAndAlerts();
              }}
            >
              <label>
                <div className="stat-cell-label">Stock</div>
                <select className="select" value={extSym} onChange={(e) => setExtSym(e.target.value)}>
                  {stocks.map((s) => (
                    <option key={s.symbol} value={s.symbol}>{cleanTicker(s.symbol)}</option>
                  ))}
                </select>
              </label>
              <label>
                <div className="stat-cell-label">Broker</div>
                <input className="input" value={extBroker} onChange={(e) => setExtBroker(e.target.value)} required />
              </label>
              <label>
                <div className="stat-cell-label">Qty</div>
                <input className="input mono" type="number" min="1" value={extQty} onChange={(e) => setExtQty(e.target.value)} required />
              </label>
              <label>
                <div className="stat-cell-label">Avg Buy Price (₹)</div>
                <input className="input mono" type="number" step="0.05" min="1" value={extAvg} onChange={(e) => setExtAvg(e.target.value)} required />
              </label>
              <button type="submit" className="btn btn-primary">Save Tracking Row</button>
            </form>
          )}

          {showExtCsv && (
            <form
              style={{ display: 'flex', flexDirection: 'column', gap: 8, padding: 12, background: 'var(--bg-elevated)', borderRadius: 10 }}
              onSubmit={async (e) => {
                e.preventDefault();
                await api.importExternalCsv(userId, extCsvText, extBroker);
                setShowExtCsv(false);
                setExtMsg('Imported external broker CSV holdings cleanly.');
                await loadTrackerAndAlerts();
              }}
            >
              <div className="stat-cell-label">Paste Broker CSV (symbol,quantity,avgBuyPrice[,broker,buyDate])</div>
              <textarea
                className="input mono"
                rows={4}
                value={extCsvText}
                onChange={(e) => setExtCsvText(e.target.value)}
              />
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
                <button type="button" className="btn btn-sm" onClick={() => setShowExtCsv(false)}>Cancel</button>
                <button type="submit" className="btn btn-sm btn-primary">Import External CSV</button>
              </div>
            </form>
          )}

          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Stock · Broker</th>
                  <th>Qty &amp; Avg Cost</th>
                  <th>Live Price</th>
                  <th>Current (Invested)</th>
                  <th>Unrealized P&amp;L</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                {extHoldings.map((eh) => {
                  const up = eh.unrealizedPnl >= 0;
                  return (
                    <tr key={eh.id}>
                      <td>
                        <div style={{ fontWeight: 700 }}>{cleanTicker(eh.symbol)}</div>
                        <span className="badge badge-neutral" style={{ fontSize: 10 }}>{eh.brokerName}</span>
                      </td>
                      <td className="mono">{eh.quantity} sh · {formatMoney(eh.avgBuyPrice)}</td>
                      <td className="mono">{formatMoney(eh.currentPrice)}</td>
                      <td className="mono">
                        <strong>{formatMoney(eh.marketValue)}</strong>{' '}
                        <span style={{ fontSize: 11, color: 'var(--text-muted)' }}>({formatMoney(eh.investedValue)})</span>
                      </td>
                      <td className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 700 }}>
                        {formatSignedMoney(eh.unrealizedPnl)} ({formatPercent(eh.unrealizedPnlPercent)})
                      </td>
                      <td>
                        <button
                          className="btn btn-sm btn-down"
                          onClick={async () => {
                            await api.deleteExternalHolding(eh.id, userId);
                            await loadTrackerAndAlerts();
                          }}
                        >
                          <Trash2 size={12} />
                        </button>
                      </td>
                    </tr>
                  );
                })}
                {extHoldings.length === 0 && (
                  <tr>
                    <td colSpan={6} style={{ textAlign: 'center', padding: 18, color: 'var(--text-muted)' }}>
                      Track your actual Zerodha / Groww / Upstox shares here against live NSE prices without spending paper Demat cash.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      {/* Real-Time Price Alerts Panel */}
      <div className="panel" style={{ marginTop: 16 }}>
        <div className="panel-header">
          <div className="panel-title">
            <Bell size={15} color="#00b386" /> Real-Time SSE Price Alerts ({alerts.length})
          </div>
          <span className="badge badge-neutral">Evaluated Every Market Tick</span>
        </div>
        <div className="panel-body">
          <form
            style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'end', marginBottom: 12 }}
            onSubmit={async (e) => {
              e.preventDefault();
              await api.createPriceAlert({
                userId,
                symbol: alertSym,
                conditionType: alertCond,
                targetValue: Number(alertTarget),
              });
              await loadTrackerAndAlerts();
            }}
          >
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 3 }}>Stock</div>
              <select className="select" style={{ width: 150 }} value={alertSym} onChange={(e) => setAlertSym(e.target.value)}>
                {stocks.map((s) => (
                  <option key={s.symbol} value={s.symbol}>{cleanTicker(s.symbol)}</option>
                ))}
              </select>
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 3 }}>Condition</div>
              <select
                className="select"
                style={{ width: 155 }}
                value={alertCond}
                onChange={(e) => setAlertCond(e.target.value as 'ABOVE' | 'BELOW' | 'PCT_CHANGE')}
              >
                <option value="ABOVE">Crosses Above (₹)</option>
                <option value="BELOW">Drops Below (₹)</option>
                <option value="PCT_CHANGE">1D Move &gt;= (%)</option>
              </select>
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 3 }}>Threshold</div>
              <input
                className="input mono"
                style={{ width: 125 }}
                type="number"
                step="0.05"
                min="0.1"
                value={alertTarget}
                onChange={(e) => setAlertTarget(e.target.value)}
                required
              />
            </label>
            <button type="submit" className="btn btn-primary">+ Set Alert</button>
          </form>

          {alerts.length > 0 && (
            <div className="table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>Stock</th>
                    <th>Rule</th>
                    <th>Status</th>
                    <th>Triggered Info</th>
                    <th>Remove</th>
                  </tr>
                </thead>
                <tbody>
                  {alerts.map((a) => (
                    <tr key={a.id}>
                      <td style={{ fontWeight: 700 }}>{cleanTicker(a.symbol)}</td>
                      <td className="mono">
                        {a.conditionType} {a.conditionType === 'PCT_CHANGE' ? `${a.targetValue}%` : formatMoney(a.targetValue)}
                      </td>
                      <td>
                        <span className={`badge ${a.status === 'TRIGGERED' ? 'badge-up' : 'badge-warn'}`}>
                          {a.status}
                        </span>
                      </td>
                      <td className="mono" style={{ fontSize: 11.5 }}>
                        {a.triggeredPrice ? `${formatMoney(a.triggeredPrice)} @ ${formatDateTime(a.triggeredAt ?? a.createdAt)}` : 'Watching ticks...'}
                      </td>
                      <td>
                        <button
                          className="btn btn-sm"
                          onClick={async () => {
                            await api.deletePriceAlert(a.id, userId);
                            await loadTrackerAndAlerts();
                          }}
                        >
                          <Trash2 size={12} />
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

import { Activity, Building2, Calendar, Filter, Flame, RefreshCw, TrendingDown, TrendingUp } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import type { CorporateAction, MarketOverview, StockSnapshot } from '../types';
import { cleanTicker, formatMoney, formatPercent } from '../utils/format';

interface MarketScreenerViewProps {
  onSelectAndTrade: (symbol: string) => void;
  onRefreshAccount: () => Promise<void>;
}

const SECTORS = ['ALL', 'Banking', 'Technology', 'Energy', 'FMCG', 'Automobile', 'Consumer', 'Telecom', 'Pharma'];

export function MarketScreenerView({ onSelectAndTrade, onRefreshAccount }: MarketScreenerViewProps) {
  const [overview, setOverview] = useState<MarketOverview | null>(null);
  const [screenerRows, setScreenerRows] = useState<StockSnapshot[]>([]);
  const [corpActions, setCorpActions] = useState<CorporateAction[]>([]);
  const [loading, setLoading] = useState(true);
  const [applyingId, setApplyingId] = useState<number | null>(null);
  const [actionMsg, setActionMsg] = useState<string | null>(null);
  const [actionErr, setActionErr] = useState<string | null>(null);

  const [sector, setSector] = useState('ALL');
  const [maxPe, setMaxPe] = useState('');
  const [minRoe, setMinRoe] = useState('');
  const [minDiv, setMinDiv] = useState('');
  const [sortBy, setSortBy] = useState('roe_desc');

  const loadScreener = useCallback(async () => {
    const rows = await api.screenStocks({
      sector,
      maxPe: maxPe.trim() || undefined,
      minRoe: minRoe.trim() || undefined,
      minDivYield: minDiv.trim() || undefined,
      sortBy,
    });
    setScreenerRows(rows);
  }, [sector, maxPe, minRoe, minDiv, sortBy]);

  const loadAll = useCallback(async () => {
    setLoading(true);
    try {
      const [ov, actions] = await Promise.all([api.getMarketOverview(), api.getCorporateActions()]);
      setOverview(ov);
      setCorpActions(actions);
      await loadScreener();
    } finally {
      setLoading(false);
    }
  }, [loadScreener]);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  async function handleApplyAction(id: number) {
    setApplyingId(id);
    setActionErr(null);
    setActionMsg(null);
    try {
      const updated = await api.applyCorporateAction(id);
      setCorpActions((prev) => prev.map((a) => (a.id === id ? updated : a)));
      setActionMsg(
        `Applied ${updated.actionType} (${cleanTicker(updated.symbol)}): Portfolio holdings, Tax Lots & Demat wallet updated atomically.`
      );
      await onRefreshAccount();
    } catch (err) {
      setActionErr(err instanceof Error ? err.message : 'Failed to apply corporate action');
    } finally {
      setApplyingId(null);
    }
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      {/* Header + Provider Health Telemetry */}
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 10,
        }}
      >
        <div>
          <h2 style={{ margin: 0, fontSize: 19, fontWeight: 700 }}>
            Market Overview, Fundamentals Screener &amp; Corporate Calendar
          </h2>
          <div style={{ fontSize: 12, color: 'var(--text-secondary)', marginTop: 2 }}>
            NSE/BSE sector heatmap, P/E · ROE valuation filters, 52-week momentum, and dividends/splits/bonus actions
          </div>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          {overview?.dataHealth && (
            <span
              className={`badge ${overview.dataHealth.stale ? 'badge-warn' : 'badge-up'}`}
              title={`Last synced: ${overview.dataHealth.lastFreshAt}`}
            >
              <Activity size={12} />
              {overview.dataHealth.activeProvider} ·{' '}
              {overview.dataHealth.stale
                ? `Delayed (${overview.dataHealth.dataDelaySeconds}s)`
                : `Live (${overview.dataHealth.dataDelaySeconds}s lag)`}
            </span>
          )}
          <button className="btn btn-sm" onClick={() => void loadAll()} disabled={loading}>
            <RefreshCw size={12} /> Refresh
          </button>
        </div>
      </div>

      {/* Sector Heatmap */}
      {overview && (
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">
              <Flame size={15} color="#00b386" /> Sector Performance Heatmap
            </div>
            <span className="badge badge-neutral">Live Intraday Average</span>
          </div>
          <div className="panel-body">
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(175px, 1fr))', gap: 10 }}>
              {overview.sectorHeatmap.map((sec) => {
                const up = sec.avgChangePercent >= 0;
                return (
                  <button
                    key={sec.sector}
                    type="button"
                    onClick={() => setSector(sec.sector)}
                    style={{
                      textAlign: 'left',
                      padding: '12px 13px',
                      borderRadius: 10,
                      border: `1px solid ${up ? 'var(--up-border)' : 'var(--down-border)'}`,
                      background: up ? 'var(--up-bg)' : 'var(--down-bg)',
                      cursor: 'pointer',
                      color: 'var(--text-primary)',
                    }}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                      <span style={{ fontWeight: 700, fontSize: 13 }}>{sec.sector}</span>
                      <span className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 700, fontSize: 13 }}>
                        {formatPercent(sec.avgChangePercent)}
                      </span>
                    </div>
                    <div style={{ fontSize: 11, color: 'var(--text-secondary)', marginTop: 6, display: 'flex', justifyContent: 'space-between' }}>
                      <span>{sec.advancers} Up / {sec.decliners} Dn</span>
                      <span className="mono">Lead: {cleanTicker(sec.topSymbol)}</span>
                    </div>
                  </button>
                );
              })}
            </div>
          </div>
        </section>
      )}

      {/* Top Gainers / Losers / 52W Highs */}
      {overview && (
        <div className="screener-trio">
          <section className="panel">
            <div className="panel-header">
              <div className="panel-title">
                <TrendingUp size={15} color="#00b386" /> Top Gainers
              </div>
              <span className="badge badge-up">Day Leaders</span>
            </div>
            <div className="panel-body" style={{ padding: 0 }}>
              {overview.topGainers.map((s) => (
                <div key={s.symbol} className="screener-mini-row" onClick={() => onSelectAndTrade(s.symbol)}>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontWeight: 700, fontSize: 13 }}>{cleanTicker(s.symbol)}</div>
                    <div style={{ fontSize: 11, color: 'var(--text-muted)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {s.companyName}
                    </div>
                  </div>
                  <span className="badge badge-neutral" style={{ fontSize: 10.5 }}>{s.sector}</span>
                  <div style={{ textAlign: 'right', flexShrink: 0, minWidth: 78 }}>
                    <div className="mono" style={{ fontWeight: 700 }}>{formatMoney(s.currentPrice, s.currency)}</div>
                    <div className="mono up-text" style={{ fontSize: 11.5, fontWeight: 600 }}>
                      {formatPercent(s.changePercent)}
                    </div>
                  </div>
                </div>
              ))}
            </div>
          </section>

          <section className="panel">
            <div className="panel-header">
              <div className="panel-title">
                <TrendingDown size={15} color="#eb5b3c" /> Top Losers
              </div>
              <span className="badge badge-down">Decliners</span>
            </div>
            <div className="panel-body" style={{ padding: 0 }}>
              {overview.topLosers.map((s) => (
                <div key={s.symbol} className="screener-mini-row" onClick={() => onSelectAndTrade(s.symbol)}>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontWeight: 700, fontSize: 13 }}>{cleanTicker(s.symbol)}</div>
                    <div style={{ fontSize: 11, color: 'var(--text-muted)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {s.companyName}
                    </div>
                  </div>
                  <span className="badge badge-neutral" style={{ fontSize: 10.5 }}>{s.sector}</span>
                  <div style={{ textAlign: 'right', flexShrink: 0, minWidth: 78 }}>
                    <div className="mono" style={{ fontWeight: 700 }}>{formatMoney(s.currentPrice, s.currency)}</div>
                    <div className="mono down-text" style={{ fontSize: 11.5, fontWeight: 600 }}>
                      {formatPercent(s.changePercent)}
                    </div>
                  </div>
                </div>
              ))}
            </div>
          </section>

          <section className="panel">
            <div className="panel-header">
              <div className="panel-title">
                <Building2 size={15} color="#5367ff" /> Near 52-Week Highs
              </div>
              <span className="badge badge-neutral">Momentum Watch</span>
            </div>
            <div className="panel-body" style={{ padding: 0 }}>
              {overview.near52WeekHighs.map((s) => {
                const distPct = s.fiftyTwoWeekHigh > 0
                  ? ((s.currentPrice - s.fiftyTwoWeekHigh) / s.fiftyTwoWeekHigh) * 100
                  : 0;
                return (
                  <div key={s.symbol} className="screener-mini-row" onClick={() => onSelectAndTrade(s.symbol)}>
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div style={{ fontWeight: 700, fontSize: 13 }}>{cleanTicker(s.symbol)}</div>
                      <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                        52W High: {formatMoney(s.fiftyTwoWeekHigh, s.currency)}
                      </div>
                    </div>
                    <span className="mono badge badge-neutral" style={{ fontSize: 10.5 }}>{distPct.toFixed(1)}% off</span>
                    <div className="mono" style={{ fontWeight: 700, flexShrink: 0, minWidth: 76, textAlign: 'right' }}>
                      {formatMoney(s.currentPrice, s.currency)}
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        </div>
      )}

      {/* Fundamental Stock Screener */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <Filter size={15} color="#00b386" /> Equity Fundamental Screener ({screenerRows.length} matches)
          </div>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            <button
              type="button"
              className="btn btn-sm"
              onClick={() => {
                setSector('ALL');
                setMaxPe('25');
                setMinRoe('15');
                setMinDiv('');
                setSortBy('pe_asc');
              }}
            >
              Value Picks (P/E ≤ 25)
            </button>
            <button
              type="button"
              className="btn btn-sm"
              onClick={() => {
                setSector('Technology');
                setMaxPe('');
                setMinRoe('22');
                setMinDiv('');
                setSortBy('roe_desc');
              }}
            >
              IT High-ROE Leaders
            </button>
            <button
              type="button"
              className="btn btn-sm"
              onClick={() => {
                setSector('ALL');
                setMaxPe('');
                setMinRoe('');
                setMinDiv('2.0');
                setSortBy('div_desc');
              }}
            >
              Dividend Yield ≥ 2%
            </button>
          </div>
        </div>

        <div className="panel-body">
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))',
              gap: 10,
              marginBottom: 14,
              alignItems: 'end',
            }}
          >
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>Sector</div>
              <select className="select" value={sector} onChange={(e) => setSector(e.target.value)}>
                {SECTORS.map((sec) => (
                  <option key={sec} value={sec}>{sec}</option>
                ))}
              </select>
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>Max P/E Ratio</div>
              <input
                className="input mono"
                type="number"
                placeholder="e.g. 25"
                value={maxPe}
                onChange={(e) => setMaxPe(e.target.value)}
              />
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>Min ROE (%)</div>
              <input
                className="input mono"
                type="number"
                placeholder="e.g. 18"
                value={minRoe}
                onChange={(e) => setMinRoe(e.target.value)}
              />
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>Min Div Yield (%)</div>
              <input
                className="input mono"
                type="number"
                step="0.1"
                placeholder="e.g. 1.5"
                value={minDiv}
                onChange={(e) => setMinDiv(e.target.value)}
              />
            </label>
            <label>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>Sort By</div>
              <select className="select" value={sortBy} onChange={(e) => setSortBy(e.target.value)}>
                <option value="roe_desc">ROE % (High → Low)</option>
                <option value="pe_asc">P/E Ratio (Low → High)</option>
                <option value="div_desc">Dividend Yield (High → Low)</option>
                <option value="mcap_desc">Market Cap (Large → Small)</option>
                <option value="gainers">Day Gainers (%)</option>
              </select>
            </label>
          </div>

          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Stock</th>
                  <th>Sector</th>
                  <th>LTP (1D %)</th>
                  <th>P/E Ratio</th>
                  <th>ROE %</th>
                  <th>Div Yield</th>
                  <th>EPS</th>
                  <th>Debt / Eq</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                {screenerRows.map((s) => {
                  const f = s.fundamentals;
                  const up = s.changePercent >= 0;
                  return (
                    <tr key={s.symbol}>
                      <td>
                        <div style={{ fontWeight: 700 }}>{cleanTicker(s.symbol)}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>{s.companyName}</div>
                      </td>
                      <td><span className="badge badge-neutral">{s.sector}</span></td>
                      <td className="mono">
                        <div style={{ fontWeight: 700 }}>{formatMoney(s.currentPrice, s.currency)}</div>
                        <div className={up ? 'up-text' : 'down-text'} style={{ fontSize: 11 }}>
                          {formatPercent(s.changePercent)}
                        </div>
                      </td>
                      <td className="mono">{f ? f.peRatio.toFixed(2) : '-'}</td>
                      <td className="mono up-text" style={{ fontWeight: 600 }}>{f ? `${f.roePercent.toFixed(1)}%` : '-'}</td>
                      <td className="mono">{f ? `${f.dividendYieldPercent.toFixed(2)}%` : '-'}</td>
                      <td className="mono">{f ? `₹${f.eps.toFixed(2)}` : '-'}</td>
                      <td className="mono">{f ? f.debtToEquity.toFixed(2) : '-'}</td>
                      <td>
                        <button className="btn btn-sm btn-primary" onClick={() => onSelectAndTrade(s.symbol)}>
                          Chart &amp; Trade
                        </button>
                      </td>
                    </tr>
                  );
                })}
                {screenerRows.length === 0 && (
                  <tr>
                    <td colSpan={9} style={{ textAlign: 'center', padding: 20, color: 'var(--text-muted)' }}>
                      No equities match all current screener thresholds. Relax P/E or ROE filters above.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </div>
      </section>

      {/* Corporate Actions & Earnings Calendar */}
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <Calendar size={15} color="#00b386" /> Corporate Actions &amp; Dividend / Split / Bonus Calendar
          </div>
          <span className="badge badge-neutral">Holdings &amp; FIFO Tax Lot Aware</span>
        </div>
        <div className="panel-body">
          {actionErr && <div className="alert-error" style={{ marginBottom: 10 }}>{actionErr}</div>}
          {actionMsg && <div className="alert-success" style={{ marginBottom: 10 }}>{actionMsg}</div>}
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Stock</th>
                  <th>Action</th>
                  <th>Ex-Date</th>
                  <th>Ratio / Payout</th>
                  <th>Details</th>
                  <th>Status / Apply</th>
                </tr>
              </thead>
              <tbody>
                {corpActions.map((ca) => (
                  <tr key={ca.id}>
                    <td style={{ fontWeight: 700 }}>{cleanTicker(ca.symbol)}</td>
                    <td>
                      <span className={`badge ${ca.actionType === 'DIVIDEND' ? 'badge-up' : 'badge-warn'}`}>
                        {ca.actionType}
                      </span>
                    </td>
                    <td className="mono">{ca.exDate}</td>
                    <td className="mono" style={{ fontWeight: 700 }}>
                      {ca.actionType === 'DIVIDEND'
                        ? `₹${ca.ratioOrAmount.toFixed(2)} / sh`
                        : ca.actionType === 'BONUS'
                          ? `${ca.ratioOrAmount}:1 Bonus`
                          : `1:${ca.ratioOrAmount} Split`}
                    </td>
                    <td style={{ whiteSpace: 'normal', minWidth: 240, fontSize: 12, color: 'var(--text-secondary)' }}>
                      {ca.description}
                    </td>
                    <td>
                      {ca.applied ? (
                        <span className="badge badge-up">Applied to Holdings</span>
                      ) : (
                        <button
                          className="btn btn-sm btn-primary"
                          disabled={applyingId === ca.id}
                          onClick={() => void handleApplyAction(ca.id)}
                        >
                          {applyingId === ca.id ? 'Applying...' : 'Process Ex-Date'}
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </section>
    </div>
  );
}

import {
  AreaSeries,
  CandlestickSeries,
  createChart,
  HistogramSeries,
  LineSeries,
  type UTCTimestamp,
} from 'lightweight-charts';
import {
  BarChart2,
  Bell,
  Bookmark,
  Calendar,
  ExternalLink,
  Gauge,
  Newspaper,
  Plus,
  Sparkles,
  TrendingUp,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import type {
  ChartRange,
  PriceTick,
  StockInsightsResponse,
  StockSnapshot,
  WatchlistRecord,
} from '../types';
import { buildRobustChartOptions } from '../utils/chartHelpers';
import {
  cleanTicker,
  formatCompactNumber,
  formatDateTime,
  formatMoney,
  formatPercent,
  formatSignedMoney,
} from '../utils/format';

interface PriceChartProps {
  stock: StockSnapshot | undefined;
  history: PriceTick[];
  chartRange: ChartRange;
  theme: 'light' | 'dark';
  insights: StockInsightsResponse | null;
  insightsLoading: boolean;
  watchlists: WatchlistRecord[];
  onChangeRange: (range: ChartRange) => void;
  onSaveToWatchlist: (watchlistId: number, symbol: string, add: boolean) => Promise<void>;
  onCreateWatchlist: (name: string) => Promise<void>;
  onCreatePriceAlert?: (symbol: string, cond: 'ABOVE' | 'BELOW' | 'PCT_CHANGE', target: number) => Promise<void>;
  onOpenAiCopilot?: () => void;
}

const RANGES: ChartRange[] = ['1D', '1W', '1M', '1Y', '5Y'];

export function PriceChart({
  stock,
  history,
  chartRange,
  theme,
  insights,
  insightsLoading,
  watchlists,
  onChangeRange,
  onSaveToWatchlist,
  onCreateWatchlist,
  onCreatePriceAlert,
  onOpenAiCopilot,
}: PriceChartProps) {
  const [chartMode, setChartMode] = useState<'area' | 'candle'>('area');
  const [showSma, setShowSma] = useState(true);
  const [subTab, setSubTab] = useState<'overview' | 'technicals' | 'news'>('overview');
  const [wlMenuOpen, setWlMenuOpen] = useState(false);
  const [alertMenuOpen, setAlertMenuOpen] = useState(false);
  const [alertCond, setAlertCond] = useState<'ABOVE' | 'BELOW' | 'PCT_CHANGE'>('ABOVE');
  const [alertVal, setAlertVal] = useState('');
  const [alertMsg, setAlertMsg] = useState<string | null>(null);
  const [newWlName, setNewWlName] = useState('');
  const [hoveredOhlc, setHoveredOhlc] = useState<PriceTick | null>(null);

  const chartContainerRef = useRef<HTMLDivElement>(null);
  const wlMenuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    function onOutside(e: MouseEvent) {
      if (wlMenuRef.current && !wlMenuRef.current.contains(e.target as Node)) {
        setWlMenuOpen(false);
      }
    }
    document.addEventListener('mousedown', onOutside);
    return () => document.removeEventListener('mousedown', onOutside);
  }, []);

  // Deduplicate & sort ticks strictly ascending in UTC seconds for TradingView Lightweight Charts
  const cleanBars = useMemo(() => {
    const bySec = new Map<number, PriceTick>();
    for (const t of history) {
      const sec = Math.floor(new Date(t.timestamp).getTime() / 1000);
      if (!Number.isNaN(sec) && sec > 0) {
        bySec.set(sec, t);
      }
    }
    return Array.from(bySec.entries())
      .sort((a, b) => a[0] - b[0])
      .map(([sec, t]) => ({ time: sec as UTCTimestamp, tick: t }));
  }, [history]);

  // Compute exact return for the selected chart timeframe (1D uses prevClose, 1W..5Y compare period start vs current price)
  const periodStartPrice = useMemo(() => {
    if (!stock) return 0;
    if (chartRange === '1D' || cleanBars.length === 0) {
      return stock.previousClose > 0 ? stock.previousClose : stock.dayOpen;
    }
    return cleanBars[0].tick.close;
  }, [stock, chartRange, cleanBars]);

  const rangeDelta = stock
    ? chartRange === '1D'
      ? stock.changeAmount
      : Number((stock.currentPrice - periodStartPrice).toFixed(2))
    : 0;
  const rangePct = stock
    ? chartRange === '1D'
      ? stock.changePercent
      : periodStartPrice > 0
        ? Number((((stock.currentPrice - periodStartPrice) * 100) / periodStartPrice).toFixed(2))
        : 0
    : 0;
  const positive = rangeDelta >= 0;

  // Mount & update institutional TradingView Canvas chart
  useEffect(() => {
    const container = chartContainerRef.current;
    if (!container || !stock) return;

    const isDark = theme === 'dark';
    const accent = positive ? '#00b386' : '#eb5b3c';
    const isIndex = stock.symbol.startsWith('^');

    const chart = createChart(
      container,
      buildRobustChartOptions({
        theme,
        height: 320,
        widthFallback: container.clientWidth || 680,
        timeVisible: chartRange === '1D' || chartRange === '1W',
        bottomMargin: isIndex ? 0.1 : 0.2,
      })
    );

    const baselineColor = isDark ? 'rgba(148, 163, 184, 0.45)' : 'rgba(100, 116, 139, 0.5)';

    if (chartMode === 'area') {
      const areaSeries = chart.addSeries(AreaSeries, {
        lineColor: accent,
        topColor: positive ? 'rgba(0, 179, 134, 0.22)' : 'rgba(235, 91, 60, 0.20)',
        bottomColor: positive ? 'rgba(0, 179, 134, 0.01)' : 'rgba(235, 91, 60, 0.01)',
        lineWidth: 2,
      });
      areaSeries.setData(cleanBars.map((b) => ({ time: b.time, value: b.tick.close })));
      if (periodStartPrice > 0) {
        areaSeries.createPriceLine({
          price: periodStartPrice,
          color: baselineColor,
          lineWidth: 1,
          lineStyle: 2,
          axisLabelVisible: false,
          title: chartRange === '1D' ? 'Prev Close' : `${chartRange} Start`,
        });
      }
    } else {
      const candleSeries = chart.addSeries(CandlestickSeries, {
        upColor: '#00b386',
        downColor: '#eb5b3c',
        borderUpColor: '#00b386',
        borderDownColor: '#eb5b3c',
        wickUpColor: '#00b386',
        wickDownColor: '#eb5b3c',
      });
      candleSeries.setData(
        cleanBars.map((b) => ({
          time: b.time,
          open: b.tick.open,
          high: b.tick.high,
          low: b.tick.low,
          close: b.tick.close,
        }))
      );
      if (periodStartPrice > 0) {
        candleSeries.createPriceLine({
          price: periodStartPrice,
          color: baselineColor,
          lineWidth: 1,
          lineStyle: 2,
          axisLabelVisible: false,
          title: chartRange === '1D' ? 'Prev Close' : `${chartRange} Start`,
        });
      }
    }

    if (showSma && cleanBars.length >= 5) {
      const smaLine = chart.addSeries(LineSeries, {
        color: isDark ? '#818cf8' : '#6366f1',
        lineWidth: 1,
        priceLineVisible: false,
        lastValueVisible: false,
      });
      const period = 20;
      const smaData = cleanBars.map((b, idx) => {
        const start = Math.max(0, idx - period + 1);
        let sum = 0;
        for (let i = start; i <= idx; i++) sum += cleanBars[i].tick.close;
        return { time: b.time, value: Number((sum / (idx - start + 1)).toFixed(2)) };
      });
      smaLine.setData(smaData);
    }

    const hasVol = !isIndex && cleanBars.some((b) => b.tick.volume > 0);
    if (hasVol) {
      const volSeries = chart.addSeries(HistogramSeries, {
        priceFormat: { type: 'volume' },
        priceScaleId: '',
        lastValueVisible: false,
        priceLineVisible: false,
      });
      volSeries.priceScale().applyOptions({
        scaleMargins: { top: 0.85, bottom: 0 },
      });
      volSeries.setData(
        cleanBars.map((b) => ({
          time: b.time,
          value: b.tick.volume,
          color: b.tick.close >= b.tick.open ? 'rgba(0, 179, 134, 0.18)' : 'rgba(235, 91, 60, 0.18)',
        }))
      );
    }

    chart.timeScale().fitContent();

    chart.subscribeCrosshairMove((param) => {
      if (!param.time) {
        setHoveredOhlc(null);
        return;
      }
      const match = cleanBars.find((b) => b.time === param.time);
      setHoveredOhlc(match ? match.tick : null);
    });

    const ro = new ResizeObserver(() => {
      chart.timeScale().fitContent();
    });
    ro.observe(container);

    return () => {
      ro.disconnect();
      chart.remove();
    };
  }, [cleanBars, chartMode, showSma, theme, chartRange, stock?.symbol, positive, periodStartPrice]);

  if (!stock) {
    return (
      <section className="panel">
        <div className="panel-body" style={{ padding: 40, textAlign: 'center', color: 'var(--text-muted)' }}>
          Loading market quote...
        </div>
      </section>
    );
  }

  const currency = stock.currency || 'INR';
  const activeBar = hoveredOhlc ?? (cleanBars.length > 0 ? cleanBars[cleanBars.length - 1].tick : null);
  const activeBarUp = activeBar ? activeBar.close >= activeBar.open : positive;
  const w52Span = Math.max(0.01, stock.fiftyTwoWeekHigh - stock.fiftyTwoWeekLow);
  const w52Pct = Math.max(0, Math.min(100, ((stock.currentPrice - stock.fiftyTwoWeekLow) / w52Span) * 100));
  const savedInAnyWatchlist = watchlists.some((w) => w.symbols.includes(stock.symbol));

  const matchingInsights = insights && insights.stock?.symbol === stock.symbol ? insights : null;
  const tech = matchingInsights?.technicals;
  const ai = matchingInsights?.aiInsights;
  const newsList = matchingInsights?.news ?? [];

  async function handleCreateWl(e: React.FormEvent) {
    e.preventDefault();
    if (!newWlName.trim()) return;
    await onCreateWatchlist(newWlName.trim());
    setNewWlName('');
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <section className="panel" style={{ overflow: 'visible' }}>
        <div className="panel-body">
          <div className="quote-header">
            <div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <span style={{ fontSize: 21, fontWeight: 700 }}>{stock.companyName}</span>
                <span className="badge badge-neutral mono">
                  {cleanTicker(stock.symbol)} · {stock.exchange}
                </span>
                <span className="badge badge-neutral">{stock.sector}</span>
              </div>

              <div style={{ display: 'flex', alignItems: 'baseline', gap: 12, marginTop: 6, flexWrap: 'wrap' }}>
                <span className="quote-price mono">{formatMoney(stock.currentPrice, currency)}</span>
                <span className={`mono ${positive ? 'up-text' : 'down-text'}`} style={{ fontSize: 14, fontWeight: 700 }}>
                  {formatSignedMoney(rangeDelta, currency)} ({formatPercent(rangePct)}) {chartRange}
                </span>
                {chartRange !== '1D' && (
                  <span
                    className={`badge mono ${stock.changeAmount >= 0 ? 'badge-up' : 'badge-down'}`}
                    style={{ fontSize: 10.5 }}
                  >
                    1D: {formatPercent(stock.changePercent)}
                  </span>
                )}
                <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                  As of {formatDateTime(stock.updatedAt)}
                </span>
              </div>
            </div>

            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
              {/* Save to Custom Watchlist Dropdown */}
              <div style={{ position: 'relative' }} ref={wlMenuRef}>
                <button
                  type="button"
                  className={`btn btn-sm ${savedInAnyWatchlist ? 'btn-primary' : ''}`}
                  onClick={() => setWlMenuOpen((o) => !o)}
                >
                  <Bookmark size={12} fill={savedInAnyWatchlist ? 'currentColor' : 'none'} />
                  {savedInAnyWatchlist ? 'In Watchlist' : '+ Watchlist'}
                </button>
                {wlMenuOpen && (
                  <div className="search-dropdown" style={{ left: 0, right: 'auto', width: 255, padding: 12, zIndex: 90 }}>
                    <div style={{ fontWeight: 700, fontSize: 12.5, marginBottom: 8 }}>
                      Save {cleanTicker(stock.symbol)} to Watchlist
                    </div>
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 10 }}>
                      {watchlists.map((wl) => {
                        const checked = wl.symbols.includes(stock.symbol);
                        return (
                          <label
                            key={wl.id}
                            style={{
                              display: 'flex',
                              justifyContent: 'space-between',
                              alignItems: 'center',
                              cursor: 'pointer',
                              fontSize: 12.5,
                              padding: '4px 6px',
                              borderRadius: 6,
                              background: checked ? 'var(--brand-soft)' : 'transparent',
                            }}
                          >
                            <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7 }}>
                              <input
                                type="checkbox"
                                checked={checked}
                                onChange={() => void onSaveToWatchlist(wl.id, stock.symbol, !checked)}
                              />
                              {wl.name}
                            </span>
                            <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                              {wl.symbols.length}
                            </span>
                          </label>
                        );
                      })}
                    </div>
                    <form onSubmit={handleCreateWl} style={{ display: 'flex', gap: 5 }}>
                      <input
                        className="input"
                        style={{ padding: '5px 8px', fontSize: 11.5 }}
                        placeholder="New watchlist name..."
                        value={newWlName}
                        onChange={(e) => setNewWlName(e.target.value)}
                      />
                      <button type="submit" className="btn btn-sm btn-primary">
                        <Plus size={12} />
                      </button>
                    </form>
                  </div>
                )}
              </div>

              {/* Quick Price Alert Trigger */}
              {onCreatePriceAlert && !stock.symbol.startsWith('^') && (
                <div style={{ position: 'relative' }}>
                  <button
                    type="button"
                    className="btn btn-sm"
                    onClick={() => {
                      setAlertVal((stock.currentPrice * 1.02).toFixed(2));
                      setAlertMsg(null);
                      setAlertMenuOpen((v) => !v);
                    }}
                    title="Set Real-Time Price Alert"
                  >
                    <Bell size={12} color="#00b386" /> Alert
                  </button>
                  {alertMenuOpen && (
                    <form
                      className="search-dropdown"
                      style={{ left: 0, right: 'auto', width: 250, padding: 12, zIndex: 92 }}
                      onSubmit={async (e) => {
                        e.preventDefault();
                        await onCreatePriceAlert(stock.symbol, alertCond, Number(alertVal));
                        setAlertMsg('Real-time alert armed!');
                        setTimeout(() => setAlertMenuOpen(false), 900);
                      }}
                    >
                      <div style={{ fontWeight: 700, fontSize: 12.5, marginBottom: 8 }}>
                        Alert on {cleanTicker(stock.symbol)}
                      </div>
                      <div style={{ display: 'flex', gap: 6, marginBottom: 8 }}>
                        <select
                          className="select"
                          style={{ flex: 1, padding: '5px 6px', fontSize: 11.5 }}
                          value={alertCond}
                          onChange={(e) => setAlertCond(e.target.value as 'ABOVE' | 'BELOW' | 'PCT_CHANGE')}
                        >
                          <option value="ABOVE">Above</option>
                          <option value="BELOW">Below</option>
                          <option value="PCT_CHANGE">Move %</option>
                        </select>
                        <input
                          className="input mono"
                          style={{ width: 95, padding: '5px 7px', fontSize: 11.5 }}
                          type="number"
                          step="0.05"
                          required
                          value={alertVal}
                          onChange={(e) => setAlertVal(e.target.value)}
                        />
                      </div>
                      {alertMsg && <div className="up-text" style={{ fontSize: 11, marginBottom: 6 }}>{alertMsg}</div>}
                      <button type="submit" className="btn btn-sm btn-primary" style={{ width: '100%' }}>
                        Save SSE Alert
                      </button>
                    </form>
                  )}
                </div>
              )}

              <div className="control-group">
                <button
                  className={`btn btn-sm btn-ghost ${chartMode === 'area' ? 'active' : ''}`}
                  onClick={() => setChartMode('area')}
                >
                  <TrendingUp size={12} /> Line
                </button>
                <button
                  className={`btn btn-sm btn-ghost ${chartMode === 'candle' ? 'active' : ''}`}
                  onClick={() => setChartMode('candle')}
                >
                  <BarChart2 size={12} /> Candles
                </button>
              </div>

              <button
                className={`btn btn-sm ${showSma ? 'btn-primary' : ''}`}
                onClick={() => setShowSma((v) => !v)}
              >
                SMA 20
              </button>

              <div className="control-group">
                {RANGES.map((r) => (
                  <button
                    key={r}
                    className={`btn btn-sm btn-ghost ${chartRange === r ? 'active' : ''}`}
                    onClick={() => onChangeRange(r)}
                  >
                    {r}
                  </button>
                ))}
              </div>
            </div>
          </div>

          {activeBar && (
            <div
              className="mono"
              style={{
                display: 'flex',
                gap: 14,
                flexWrap: 'wrap',
                fontSize: 11,
                color: 'var(--text-secondary)',
                marginTop: 8,
              }}
            >
              <span>{formatDateTime(activeBar.timestamp)}</span>
              <span>O: {formatMoney(activeBar.open, currency)}</span>
              <span>H: {formatMoney(activeBar.high, currency)}</span>
              <span>L: {formatMoney(activeBar.low, currency)}</span>
              <span style={{ color: activeBarUp ? '#00b386' : '#eb5b3c', fontWeight: 700 }}>
                C: {formatMoney(activeBar.close, currency)}
              </span>
              {activeBar.volume > 0 && <span>Vol: {formatCompactNumber(activeBar.volume)}</span>}
            </div>
          )}

          {/* Institutional TradingView Lightweight-Charts Canvas (Non-shrinkable Groww behavior) */}
          <div ref={chartContainerRef} className="chart-canvas-host" style={{ height: 320, marginTop: 8 }} />
        </div>
      </section>

      {/* Groww-style Stock Deep-Dive Tabs: Overview | Technicals | News, Results & Events */}
      <section className="panel">
        <div
          className="panel-header"
          style={{ padding: '8px 14px', justifyContent: 'flex-start', gap: 6, flexWrap: 'wrap' }}
        >
          <button
            className={`nav-pill ${subTab === 'overview' ? 'active' : ''}`}
            style={{ padding: '6px 12px', fontSize: 12.5 }}
            onClick={() => setSubTab('overview')}
          >
            Overview &amp; Range
          </button>
          <button
            className={`nav-pill ${subTab === 'technicals' ? 'active' : ''}`}
            style={{ padding: '6px 12px', fontSize: 12.5 }}
            onClick={() => setSubTab('technicals')}
          >
            <Gauge size={14} /> Technicals {tech ? `(${tech.rating})` : ''}
          </button>
          <button
            className={`nav-pill ${subTab === 'news' ? 'active' : ''}`}
            style={{ padding: '6px 12px', fontSize: 12.5 }}
            onClick={() => setSubTab('news')}
          >
            <Newspaper size={14} /> News, Results &amp; Events ({newsList.length})
          </button>
        </div>

        <div className="panel-body">
          {subTab === 'overview' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              <div className="quote-stats-grid" style={{ marginTop: 0, paddingTop: 0, borderTop: 'none' }}>
                <div>
                  <div className="stat-cell-label">Today&apos;s Low / High</div>
                  <div className="stat-cell-val mono">
                    {formatMoney(stock.dayLow, currency)} – {formatMoney(stock.dayHigh, currency)}
                  </div>
                </div>
                <div>
                  <div className="stat-cell-label">52W Low / High</div>
                  <div className="stat-cell-val mono">
                    {formatMoney(stock.fiftyTwoWeekLow, currency)} – {formatMoney(stock.fiftyTwoWeekHigh, currency)}
                  </div>
                  <div
                    style={{
                      height: 5,
                      borderRadius: 99,
                      background: 'var(--border-subtle)',
                      marginTop: 5,
                      position: 'relative',
                    }}
                  >
                    <div
                      style={{
                        position: 'absolute',
                        left: `${w52Pct}%`,
                        top: -2,
                        width: 9,
                        height: 9,
                        borderRadius: '50%',
                        background: 'var(--brand)',
                        transform: 'translateX(-50%)',
                      }}
                    />
                  </div>
                </div>
                <div>
                  <div className="stat-cell-label">Open / Prev. Close</div>
                  <div className="stat-cell-val mono">
                    {formatMoney(stock.dayOpen, currency)} / {formatMoney(stock.previousClose, currency)}
                  </div>
                </div>
                <div>
                  <div className="stat-cell-label">Bid / Ask</div>
                  <div className="stat-cell-val mono">
                    {formatMoney(stock.bidPrice, currency)} / {formatMoney(stock.askPrice, currency)}
                  </div>
                </div>
                <div>
                  <div className="stat-cell-label">Volume</div>
                  <div className="stat-cell-val mono">{formatCompactNumber(stock.volume)}</div>
                </div>
              </div>

              {stock.fundamentals && !stock.symbol.startsWith('^') && (
                <div
                  className="quote-stats-grid"
                  style={{ marginTop: 0, paddingTop: 12, borderTop: '1px solid var(--border-subtle)' }}
                >
                  <div>
                    <div className="stat-cell-label">P/E Ratio</div>
                    <div className="stat-cell-val mono">{stock.fundamentals.peRatio.toFixed(2)}</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">ROE</div>
                    <div className="stat-cell-val mono up-text">{stock.fundamentals.roePercent.toFixed(1)}%</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">Div Yield</div>
                    <div className="stat-cell-val mono">{stock.fundamentals.dividendYieldPercent.toFixed(2)}%</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">EPS (TTM)</div>
                    <div className="stat-cell-val mono">{formatMoney(stock.fundamentals.eps, currency)}</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">Book Value</div>
                    <div className="stat-cell-val mono">{formatMoney(stock.fundamentals.bookValue, currency)}</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">Debt / Equity</div>
                    <div className="stat-cell-val mono">{stock.fundamentals.debtToEquity.toFixed(2)}</div>
                  </div>
                </div>
              )}

              {/* Executive Gemini AI Summary directly in Overview */}
              {ai && (
                <div
                  style={{
                    padding: '12px 14px',
                    borderRadius: 10,
                    background: 'var(--brand-soft)',
                    border: '1px solid var(--up-border)',
                  }}
                >
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      gap: 8,
                      flexWrap: 'wrap',
                      marginBottom: 6,
                    }}
                  >
                    <span style={{ fontWeight: 700, fontSize: 13, display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                      <Sparkles size={14} color="#00b386" /> Gemini AI Summary &amp; Results Brief
                    </span>
                    <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                      <span className="badge badge-up">{ai.modelUsed}</span>
                      <button type="button" className="btn btn-sm" onClick={() => setSubTab('news')}>
                        Results &amp; Events ({newsList.length})
                      </button>
                      {onOpenAiCopilot && (
                        <button type="button" className="btn btn-sm btn-primary" onClick={onOpenAiCopilot}>
                          Ask AI
                        </button>
                      )}
                    </div>
                  </div>
                  <div style={{ fontSize: 12.5, lineHeight: 1.5, color: 'var(--text-primary)' }}>
                    {ai.summary} <strong>Financials:</strong> {ai.economicResults}
                  </div>
                  <div style={{ fontSize: 10.5, color: 'var(--text-muted)', marginTop: 6 }}>
                    {insights?.educationalDisclaimer ?? 'Educational AI summary only — not SEBI-registered investment advice.'}
                  </div>
                </div>
              )}
            </div>
          )}

          {subTab === 'technicals' && (
            <div>
              {insightsLoading && !tech ? (
                <div style={{ padding: 20, color: 'var(--text-muted)' }}>Computing technical indicators...</div>
              ) : tech ? (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
                  {/* Groww Technical Sentiment Meter */}
                  <div
                    style={{
                      padding: 14,
                      borderRadius: 10,
                      background: 'var(--bg-elevated)',
                      border: '1px solid var(--border-subtle)',
                    }}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
                      <div>
                        <div className="stat-cell-label">Technical Summary Rating</div>
                        <div
                          style={{
                            fontSize: 18,
                            fontWeight: 800,
                            color: tech.rating.includes('Bullish')
                              ? 'var(--up)'
                              : tech.rating.includes('Bearish')
                                ? 'var(--down)'
                                : 'var(--warn)',
                          }}
                        >
                          {tech.rating}
                        </div>
                      </div>
                      <div style={{ display: 'flex', gap: 10, fontSize: 12 }}>
                        <span className="badge badge-up mono">Bullish: {tech.bullishCount}</span>
                        <span className="badge badge-neutral mono">Neutral: {tech.neutralCount}</span>
                        <span className="badge badge-down mono">Bearish: {tech.bearishCount}</span>
                      </div>
                    </div>
                    <div
                      style={{
                        height: 8,
                        borderRadius: 99,
                        background: 'linear-gradient(90deg, #eb5b3c 0%, #f59e0b 50%, #00b386 100%)',
                        position: 'relative',
                      }}
                    >
                      <div
                        style={{
                          position: 'absolute',
                          left: `${tech.scorePercent}%`,
                          top: -4,
                          width: 15,
                          height: 15,
                          borderRadius: '50%',
                          background: '#ffffff',
                          border: '3px solid #1e293b',
                          transform: 'translateX(-50%)',
                        }}
                      />
                    </div>
                  </div>

                  {/* Moving Averages & Oscillators */}
                  <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: 14 }}>
                    <div className="panel" style={{ boxShadow: 'none' }}>
                      <div className="panel-header" style={{ padding: '8px 12px' }}>
                        <div className="panel-title" style={{ fontSize: 12.5 }}>Moving Averages</div>
                      </div>
                      <table className="data-table">
                        <tbody>
                          {tech.movingAverages.map((ma) => (
                            <tr key={ma.name}>
                              <td style={{ fontWeight: 600 }}>{ma.name}</td>
                              <td className="mono">{formatMoney(Number(ma.value), currency)}</td>
                              <td>
                                <span
                                  className={`badge ${
                                    ma.action === 'Bullish'
                                      ? 'badge-up'
                                      : ma.action === 'Bearish'
                                        ? 'badge-down'
                                        : 'badge-neutral'
                                  }`}
                                >
                                  {ma.action}
                                </span>
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>

                    <div className="panel" style={{ boxShadow: 'none' }}>
                      <div className="panel-header" style={{ padding: '8px 12px' }}>
                        <div className="panel-title" style={{ fontSize: 12.5 }}>Oscillators &amp; Momentum</div>
                      </div>
                      <table className="data-table">
                        <tbody>
                          {tech.oscillators.map((osc) => (
                            <tr key={osc.name}>
                              <td style={{ fontWeight: 600 }}>{osc.name}</td>
                              <td className="mono">{osc.value}</td>
                              <td>
                                <span
                                  className={`badge ${
                                    osc.action === 'Bullish' || osc.action === 'Oversold'
                                      ? 'badge-up'
                                      : osc.action === 'Bearish' || osc.action === 'Overbought'
                                        ? 'badge-down'
                                        : 'badge-neutral'
                                  }`}
                                >
                                  {osc.action}
                                </span>
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </div>

                  {/* Support & Resistance Pivot Levels */}
                  <div className="panel" style={{ boxShadow: 'none' }}>
                    <div className="panel-header" style={{ padding: '8px 12px' }}>
                      <div className="panel-title" style={{ fontSize: 12.5 }}>
                        Support &amp; Resistance Levels (Classic Pivots)
                      </div>
                    </div>
                    <div
                      className="panel-body"
                      style={{
                        display: 'grid',
                        gridTemplateColumns: 'repeat(auto-fit, minmax(95px, 1fr))',
                        gap: 10,
                        padding: 12,
                      }}
                    >
                      {[
                        { lbl: 'S3', val: tech.support3, cls: 'up-text' },
                        { lbl: 'S2', val: tech.support2, cls: 'up-text' },
                        { lbl: 'S1', val: tech.support1, cls: 'up-text' },
                        { lbl: 'Pivot', val: tech.pivotPoint, cls: '' },
                        { lbl: 'R1', val: tech.resistance1, cls: 'down-text' },
                        { lbl: 'R2', val: tech.resistance2, cls: 'down-text' },
                        { lbl: 'R3', val: tech.resistance3, cls: 'down-text' },
                      ].map((lvl) => (
                        <div
                          key={lvl.lbl}
                          style={{
                            padding: 8,
                            borderRadius: 7,
                            background: 'var(--bg-elevated)',
                            textAlign: 'center',
                          }}
                        >
                          <div className="stat-cell-label">{lvl.lbl}</div>
                          <div className={`mono ${lvl.cls}`} style={{ fontWeight: 700, marginTop: 2 }}>
                            {formatMoney(lvl.val, currency)}
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
              ) : (
                <div style={{ color: 'var(--text-muted)' }}>Technical indicators unavailable.</div>
              )}
            </div>
          )}

          {subTab === 'news' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              {/* Gemini AI Research: Economic Results & Corporate Events */}
              {ai && (
                <div
                  style={{
                    padding: 14,
                    borderRadius: 10,
                    background: 'var(--brand-soft)',
                    border: '1px solid var(--up-border)',
                  }}
                >
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      marginBottom: 8,
                      flexWrap: 'wrap',
                      gap: 6,
                    }}
                  >
                    <div style={{ fontWeight: 700, display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                      <Sparkles size={15} color="#00b386" /> AI Company Results, Events &amp; Research
                    </div>
                    <span className="badge badge-up">{ai.modelUsed}</span>
                  </div>

                  <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(230px, 1fr))', gap: 10 }}>
                    <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                      <div className="stat-cell-label">Business Overview</div>
                      <div style={{ fontSize: 12.5, marginTop: 4, lineHeight: 1.45 }}>{ai.summary}</div>
                    </div>
                    <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                      <div className="stat-cell-label">Economic &amp; Financial Results</div>
                      <div style={{ fontSize: 12.5, marginTop: 4, lineHeight: 1.45 }}>{ai.economicResults}</div>
                    </div>
                    <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                      <div className="stat-cell-label" style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                        <Calendar size={11} /> Corporate Events &amp; Catalysts
                      </div>
                      <div style={{ fontSize: 12.5, marginTop: 4, lineHeight: 1.45 }}>{ai.corporateEvents}</div>
                    </div>
                    <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                      <div className="stat-cell-label">Technical &amp; Risk Outlook</div>
                      <div style={{ fontSize: 12.5, marginTop: 4, lineHeight: 1.45 }}>
                        {ai.technicalOutlook} {ai.keyRisks}
                      </div>
                    </div>
                  </div>
                </div>
              )}

              {/* Live Google News India Headlines */}
              <div>
                <div className="stat-cell-label" style={{ marginBottom: 8 }}>
                  Latest Financial News &amp; Company Headlines
                </div>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                  {newsList.map((n, i) => (
                    <a
                      key={i}
                      href={n.link}
                      target="_blank"
                      rel="noreferrer"
                      style={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'center',
                        gap: 10,
                        padding: '10px 12px',
                        borderRadius: 8,
                        background: 'var(--bg-elevated)',
                        border: '1px solid var(--border-subtle)',
                        textDecoration: 'none',
                        color: 'var(--text-primary)',
                      }}
                    >
                      <div>
                        <div style={{ fontWeight: 600, fontSize: 13 }}>{n.title}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)', marginTop: 3 }}>
                          {n.source} · {n.publishedAt}
                        </div>
                      </div>
                      <ExternalLink size={14} color="#8e92a4" style={{ flexShrink: 0 }} />
                    </a>
                  ))}
                  {newsList.length === 0 && (
                    <div style={{ color: 'var(--text-muted)', padding: 10 }}>
                      {insightsLoading ? 'Loading company news...' : 'No recent RSS headlines found.'}
                    </div>
                  )}
                </div>
              </div>
            </div>
          )}
        </div>
      </section>
    </div>
  );
}

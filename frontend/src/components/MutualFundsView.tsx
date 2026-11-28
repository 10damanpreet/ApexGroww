import { AreaSeries, createChart, type UTCTimestamp } from 'lightweight-charts';
import { Calculator, Calendar, Layers, Pause, Play, Search, Sparkles, Target, Trash2, TrendingUp } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { api } from '../api';
import type { FinancialGoal, MfAiInsights, MutualFundHolding, MutualFundInfo, SipPlan } from '../types';
import { buildRobustChartOptions } from '../utils/chartHelpers';
import { formatMoney, formatPercent, formatSignedMoney } from '../utils/format';

interface MutualFundsViewProps {
  userId: number;
  cashBalance: number;
  theme: 'light' | 'dark';
  mfHoldings: MutualFundHolding[];
  sips: SipPlan[];
  preselectedSchemeCode?: string | null;
  onRefreshMfPortfolio: () => Promise<void>;
}

const ORDINAL = (d: number) => (d === 1 || d === 21 ? `${d}st` : d === 2 || d === 22 ? `${d}nd` : d === 3 || d === 23 ? `${d}rd` : `${d}th`);

export function MutualFundsView({
  userId,
  cashBalance,
  theme,
  mfHoldings,
  sips,
  preselectedSchemeCode,
  onRefreshMfPortfolio,
}: MutualFundsViewProps) {
  const [funds, setFunds] = useState<MutualFundInfo[]>([]);
  const [selectedFund, setSelectedFund] = useState<MutualFundInfo | null>(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [loadingFunds, setLoadingFunds] = useState(true);

  const [investMode, setInvestMode] = useState<'SIP' | 'LUMPSUM'>('SIP');
  const [amountStr, setAmountStr] = useState('5000');
  const [sipDay, setSipDay] = useState(5);
  const [payFirstNow, setPayFirstNow] = useState(true);
  const [busy, setBusy] = useState(false);
  const [actionMsg, setActionMsg] = useState<string | null>(null);
  const [actionErr, setActionErr] = useState<string | null>(null);
  const [mfAi, setMfAi] = useState<MfAiInsights | null>(null);
  const [mfAiLoading, setMfAiLoading] = useState(false);
  const [hoveredNav, setHoveredNav] = useState<{ date: string; nav: number } | null>(null);

  // Interactive SIP Calculator State
  const [calcMonthly, setCalcMonthly] = useState(10000);
  const [calcRate, setCalcRate] = useState(14);
  const [calcYears, setCalcYears] = useState(10);

  // Goal-Based Investing State
  const [goals, setGoals] = useState<FinancialGoal[]>([]);
  const [goalName, setGoalName] = useState('Financial Freedom Fund');
  const [goalCategory, setGoalCategory] = useState('Retirement');
  const [goalTarget, setGoalTarget] = useState('2500000');
  const [goalYears, setGoalYears] = useState('10');
  const [goalRate, setGoalRate] = useState('12');
  const [goalSaved, setGoalSaved] = useState('100000');

  useEffect(() => {
    api.getGoals(userId).then(setGoals).catch(() => {});
  }, [userId]);

  const navChartRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    setMfAi(null);
    setHoveredNav(null);
    if (!selectedFund) return;
    let active = true;
    setMfAiLoading(true);
    api
      .getMfAi(selectedFund.schemeCode)
      .then((res) => {
        if (active) setMfAi(res);
      })
      .catch(() => {
        if (active) setMfAi(null);
      })
      .finally(() => {
        if (active) setMfAiLoading(false);
      });
    return () => {
      active = false;
    };
  }, [selectedFund?.schemeCode]);

  useEffect(() => {
    let mounted = true;
    async function loadCatalog() {
      setLoadingFunds(true);
      try {
        const list = await api.getMfCatalog();
        if (!mounted) return;
        setFunds(list);
        const match =
          (preselectedSchemeCode && list.find((f) => f.schemeCode === preselectedSchemeCode)) || list[0] || null;
        setSelectedFund(match);
      } finally {
        if (mounted) setLoadingFunds(false);
      }
    }
    void loadCatalog();
    return () => {
      mounted = false;
    };
  }, [preselectedSchemeCode]);

  useEffect(() => {
    if (!searchQuery.trim()) return;
    const t = setTimeout(async () => {
      try {
        const res = await api.searchMf(searchQuery.trim());
        if (res.length > 0) setFunds(res);
      } catch {
        // Ignore
      }
    }, 350);
    return () => clearTimeout(t);
  }, [searchQuery]);

  // TradingView NAV Chart
  const navSeriesData = useMemo(() => {
    if (!selectedFund?.navHistory?.length) return [];
    const map = new Map<number, { value: number; date: string }>();
    for (const pt of selectedFund.navHistory) {
      // AMFI date format: DD-MM-YYYY
      const parts = pt.date.split('-');
      if (parts.length === 3) {
        const iso = `${parts[2]}-${parts[1]}-${parts[0]}T00:00:00Z`;
        const sec = Math.floor(new Date(iso).getTime() / 1000);
        if (!Number.isNaN(sec) && pt.nav > 0) map.set(sec, { value: pt.nav, date: pt.date });
      }
    }
    return Array.from(map.entries())
      .sort((a, b) => a[0] - b[0])
      .map(([sec, item]) => ({ time: sec as UTCTimestamp, value: item.value, date: item.date }));
  }, [selectedFund]);

  const navUp =
    navSeriesData.length >= 2
      ? navSeriesData[navSeriesData.length - 1].value >= navSeriesData[0].value
      : (selectedFund?.return1Y ?? 0) >= 0;

  useEffect(() => {
    const el = navChartRef.current;
    if (!el || navSeriesData.length === 0) return;
    const accent = navUp ? '#00b386' : '#eb5b3c';

    const chart = createChart(
      el,
      buildRobustChartOptions({
        theme,
        height: 220,
        widthFallback: el.clientWidth || 620,
        timeVisible: false,
        bottomMargin: 0.1,
      })
    );

    const series = chart.addSeries(AreaSeries, {
      lineColor: accent,
      topColor: navUp ? 'rgba(0, 179, 134, 0.22)' : 'rgba(235, 91, 60, 0.20)',
      bottomColor: navUp ? 'rgba(0, 179, 134, 0.01)' : 'rgba(235, 91, 60, 0.01)',
      lineWidth: 2,
    });
    series.setData(navSeriesData.map((d) => ({ time: d.time, value: d.value })));
    chart.timeScale().fitContent();

    chart.subscribeCrosshairMove((param) => {
      if (!param.time) {
        setHoveredNav(null);
        return;
      }
      const match = navSeriesData.find((d) => d.time === param.time);
      setHoveredNav(match ? { date: match.date, nav: match.value } : null);
    });

    const ro = new ResizeObserver(() => {
      chart.timeScale().fitContent();
    });
    ro.observe(el);

    return () => {
      ro.disconnect();
      chart.remove();
    };
  }, [navSeriesData, theme, navUp]);

  // SIP Future Value math
  const sipCalc = useMemo(() => {
    const months = calcYears * 12;
    const r = calcRate / 12 / 100;
    const invested = calcMonthly * months;
    const futureValue =
      r > 0 ? calcMonthly * ((Math.pow(1 + r, months) - 1) / r) * (1 + r) : invested;
    const wealthGain = futureValue - invested;
    return { invested, futureValue, wealthGain };
  }, [calcMonthly, calcRate, calcYears]);

  async function handleInvestSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!selectedFund) return;
    setActionErr(null);
    setActionMsg(null);
    setBusy(true);
    try {
      const amount = Number(amountStr);
      if (investMode === 'LUMPSUM') {
        await api.investMfLumpsum(userId, selectedFund.schemeCode, amount);
        setActionMsg(`Invested ${formatMoney(amount)} lumpsum in ${selectedFund.schemeName}`);
      } else {
        const sip = await api.createSip({
          userId,
          schemeCode: selectedFund.schemeCode,
          monthlyAmount: amount,
          sipDay,
          executeFirstNow: payFirstNow,
        });
        setActionMsg(
          `Started Monthly SIP #${sip.id} (${formatMoney(sip.monthlyAmount)}/mo on day ${sip.sipDay})`
        );
      }
      await onRefreshMfPortfolio();
    } catch (err) {
      setActionErr(err instanceof Error ? err.message : 'Mutual fund transaction failed');
    } finally {
      setBusy(false);
    }
  }

  async function handleResetCatalog() {
    setSearchQuery('');
    const list = await api.getMfCatalog();
    setFunds(list);
    if (list[0]) setSelectedFund(list[0]);
  }

  const totalMfCurrent = mfHoldings.reduce((s, h) => s + h.currentValue, 0);
  const totalMfInvested = mfHoldings.reduce((s, h) => s + h.investedAmount, 0);
  const totalMfReturns = totalMfCurrent - totalMfInvested;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      {/* Top Mutual Fund Catalog + Detail + Invest/SIP Grid */}
      <div className="terminal-grid">
        {/* Left: Mutual Funds List & Search */}
        <aside className="panel">
          <div className="panel-header">
            <div className="panel-title">
              <Layers size={15} color="#00b386" /> Mutual Funds (Direct)
            </div>
            {searchQuery && (
              <button className="btn btn-sm" onClick={() => void handleResetCatalog()}>
                Top Funds
              </button>
            )}
          </div>
          <div className="panel-body" style={{ paddingBottom: 10 }}>
            <div style={{ position: 'relative' }}>
              <Search
                size={14}
                style={{
                  position: 'absolute',
                  left: 10,
                  top: '50%',
                  transform: 'translateY(-50%)',
                  color: 'var(--text-muted)',
                }}
              />
              <input
                className="input"
                style={{ paddingLeft: 30 }}
                placeholder="Search AMFI funds (e.g. Nifty, SBI, HDFC)..."
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
              />
            </div>
          </div>

          <div className="watchlist-scroll" style={{ maxHeight: 540 }}>
            {loadingFunds && (
              <div style={{ padding: 20, color: 'var(--text-muted)' }}>Fetching live AMFI NAVs...</div>
            )}
            {funds.map((f) => (
              <div
                key={f.schemeCode}
                className={`stock-row ${selectedFund?.schemeCode === f.schemeCode ? 'selected' : ''}`}
                style={{ gridTemplateColumns: '1fr auto' }}
                onClick={() => setSelectedFund(f)}
              >
                <div style={{ minWidth: 0 }}>
                  <div style={{ fontWeight: 700, fontSize: 12.5, lineHeight: 1.3 }}>{f.schemeName}</div>
                  <div style={{ fontSize: 11, color: 'var(--text-muted)', marginTop: 2 }}>
                    {f.category} · Exp {f.expenseRatio}% · NAV ₹{f.nav.toFixed(2)}
                  </div>
                </div>
                <div style={{ textAlign: 'right' }}>
                  <div className="mono up-text" style={{ fontWeight: 700, fontSize: 12.5 }}>
                    {f.return3Y.toFixed(1)}%
                  </div>
                  <div style={{ fontSize: 10, color: 'var(--text-muted)' }}>3Y CAGR</div>
                </div>
              </div>
            ))}
          </div>
        </aside>

        {/* Center: Selected Fund NAV Chart & SIP Calculator */}
        <div className="center-stack">
          {selectedFund && (
            <section className="panel">
              <div className="panel-body">
                <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
                  <div>
                    <div style={{ fontSize: 18, fontWeight: 700 }}>{selectedFund.schemeName}</div>
                    <div style={{ display: 'flex', gap: 8, marginTop: 6, flexWrap: 'wrap' }}>
                      <span className="badge badge-neutral">{selectedFund.fundHouse}</span>
                      <span className="badge badge-neutral">{selectedFund.category}</span>
                      <span className="badge badge-warn">{selectedFund.riskLevel} Risk</span>
                    </div>
                  </div>
                  <div style={{ textAlign: 'right' }}>
                    <div className="stat-cell-label">NAV ({selectedFund.navDate})</div>
                    <div className="mono" style={{ fontSize: 22, fontWeight: 800 }}>
                      ₹{selectedFund.nav.toFixed(4)}
                    </div>
                  </div>
                </div>

                <div className="quote-stats-grid" style={{ marginTop: 12 }}>
                  <div>
                    <div className="stat-cell-label">1Y Returns</div>
                    <div className={`stat-cell-val mono ${selectedFund.return1Y >= 0 ? 'up-text' : 'down-text'}`}>
                      {selectedFund.return1Y >= 0 ? '+' : ''}
                      {selectedFund.return1Y.toFixed(2)}% p.a.
                    </div>
                  </div>
                  <div>
                    <div className="stat-cell-label">3Y Returns</div>
                    <div className={`stat-cell-val mono ${selectedFund.return3Y >= 0 ? 'up-text' : 'down-text'}`}>
                      {selectedFund.return3Y >= 0 ? '+' : ''}
                      {selectedFund.return3Y.toFixed(2)}% p.a.
                    </div>
                  </div>
                  <div>
                    <div className="stat-cell-label">5Y Returns</div>
                    <div className={`stat-cell-val mono ${selectedFund.return5Y >= 0 ? 'up-text' : 'down-text'}`}>
                      {selectedFund.return5Y >= 0 ? '+' : ''}
                      {selectedFund.return5Y.toFixed(2)}% p.a.
                    </div>
                  </div>
                  <div>
                    <div className="stat-cell-label">Expense Ratio</div>
                    <div className="stat-cell-val mono">{selectedFund.expenseRatio}%</div>
                  </div>
                  <div>
                    <div className="stat-cell-label">Min. SIP</div>
                    <div className="stat-cell-val mono">{formatMoney(selectedFund.minSipAmount)}</div>
                  </div>
                </div>

                {hoveredNav && (
                  <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 10 }}>
                    NAV on {hoveredNav.date}: <strong className={navUp ? 'up-text' : 'down-text'}>₹{hoveredNav.nav.toFixed(4)}</strong>
                  </div>
                )}

                {navSeriesData.length > 1 && (
                  <div ref={navChartRef} className="chart-canvas-host" style={{ height: 220, marginTop: 10 }} />
                )}

                {/* Gemini AI Mutual Fund & SIP Advisor */}
                <div
                  style={{
                    marginTop: 14,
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
                      marginBottom: 8,
                      flexWrap: 'wrap',
                      gap: 6,
                    }}
                  >
                    <span style={{ fontWeight: 700, fontSize: 13, display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                      <Sparkles size={14} color="#00b386" /> Gemini AI Fund &amp; SIP Verdict
                      {mfAi && <span className="up-text">— {mfAi.verdict}</span>}
                    </span>
                    <span className="badge badge-up">{mfAi?.modelUsed ?? (mfAiLoading ? 'Analyzing...' : 'Gemini AI')}</span>
                  </div>
                  {mfAiLoading && !mfAi ? (
                    <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                      Evaluating NAV history, expense ratio, and SIP suitability with Gemini AI...
                    </div>
                  ) : mfAi ? (
                    <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 10 }}>
                      <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                        <div className="stat-cell-label">Fund Analysis</div>
                        <div style={{ fontSize: 12, marginTop: 4, lineHeight: 1.45 }}>{mfAi.summary}</div>
                      </div>
                      <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                        <div className="stat-cell-label">SIP Suitability</div>
                        <div style={{ fontSize: 12, marginTop: 4, lineHeight: 1.45 }}>{mfAi.sipSuitability}</div>
                      </div>
                      <div style={{ background: 'var(--bg-surface)', padding: 10, borderRadius: 8 }}>
                        <div className="stat-cell-label">Risk &amp; Expense Note</div>
                        <div style={{ fontSize: 12, marginTop: 4, lineHeight: 1.45 }}>{mfAi.riskAndExpenseNote}</div>
                      </div>
                    </div>
                  ) : null}
                </div>
              </div>
            </section>
          )}

          {/* Groww Interactive SIP Return Calculator */}
          <section className="panel">
            <div className="panel-header">
              <div className="panel-title">
                <Calculator size={15} color="#00b386" /> Groww SIP Return Calculator
              </div>
            </div>
            <div className="panel-body">
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 14 }}>
                <label>
                  <div className="stat-cell-label">Monthly SIP: {formatMoney(calcMonthly)}</div>
                  <input
                    type="range"
                    min={500}
                    max={100000}
                    step={500}
                    value={calcMonthly}
                    onChange={(e) => setCalcMonthly(Number(e.target.value))}
                    style={{ width: '100%', accentColor: '#00b386' }}
                  />
                </label>
                <label>
                  <div className="stat-cell-label">Expected Return: {calcRate}% p.a.</div>
                  <input
                    type="range"
                    min={6}
                    max={28}
                    step={0.5}
                    value={calcRate}
                    onChange={(e) => setCalcRate(Number(e.target.value))}
                    style={{ width: '100%', accentColor: '#00b386' }}
                  />
                </label>
                <label>
                  <div className="stat-cell-label">Time Period: {calcYears} Years</div>
                  <input
                    type="range"
                    min={1}
                    max={30}
                    step={1}
                    value={calcYears}
                    onChange={(e) => setCalcYears(Number(e.target.value))}
                    style={{ width: '100%', accentColor: '#00b386' }}
                  />
                </label>
              </div>

              <div className="groww-summary-card" style={{ marginTop: 14, marginBottom: 0, padding: 14 }}>
                <div>
                  <div className="groww-metric-label">Invested Amount</div>
                  <div className="groww-metric-value mono" style={{ fontSize: 17 }}>
                    {formatMoney(sipCalc.invested)}
                  </div>
                </div>
                <div>
                  <div className="groww-metric-label">Est. Wealth Gain</div>
                  <div className="groww-metric-value mono up-text" style={{ fontSize: 17 }}>
                    +{formatMoney(sipCalc.wealthGain)}
                  </div>
                </div>
                <div>
                  <div className="groww-metric-label">Projected Total Value</div>
                  <div className="groww-metric-value mono" style={{ fontSize: 17 }}>
                    {formatMoney(sipCalc.futureValue)}
                  </div>
                </div>
              </div>
            </div>
          </section>

          {/* Goal-Based Investing Planner */}
          <section className="panel">
            <div className="panel-header">
              <div className="panel-title">
                <Target size={15} color="#00b386" /> Goal-Based Wealth &amp; SIP Planner ({goals.length})
              </div>
              <span className="badge badge-neutral">Automated Monthly SIP Sizing</span>
            </div>
            <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <form
                style={{
                  display: 'grid',
                  gridTemplateColumns: 'repeat(auto-fit, minmax(135px, 1fr))',
                  gap: 8,
                  alignItems: 'end',
                }}
                onSubmit={async (e) => {
                  e.preventDefault();
                  setActionErr(null);
                  try {
                    const created = await api.createGoal({
                      userId,
                      goalName,
                      category: goalCategory,
                      targetAmount: Number(goalTarget),
                      targetYears: Number(goalYears),
                      expectedReturnPct: Number(goalRate),
                      currentSaved: Number(goalSaved),
                    });
                    setGoals((prev) => [created, ...prev]);
                    setActionMsg(`Goal "${created.goalName}" created — Required Monthly SIP: ${formatMoney(created.monthlySipContribution)}/mo`);
                  } catch (err) {
                    setActionErr(err instanceof Error ? err.message : 'Unable to save goal');
                  }
                }}
              >
                <label>
                  <div className="stat-cell-label">Goal Name</div>
                  <input className="input" required value={goalName} onChange={(e) => setGoalName(e.target.value)} />
                </label>
                <label>
                  <div className="stat-cell-label">Category</div>
                  <select className="select" value={goalCategory} onChange={(e) => setGoalCategory(e.target.value)}>
                    <option value="Retirement">Retirement</option>
                    <option value="Home">Home</option>
                    <option value="Education">Education</option>
                    <option value="Wealth">Wealth</option>
                  </select>
                </label>
                <label>
                  <div className="stat-cell-label">Target Corpus (₹)</div>
                  <input className="input mono" type="number" min="1000" required value={goalTarget} onChange={(e) => setGoalTarget(e.target.value)} />
                </label>
                <label>
                  <div className="stat-cell-label">Horizon (Yrs)</div>
                  <input className="input mono" type="number" min="1" max="50" required value={goalYears} onChange={(e) => setGoalYears(e.target.value)} />
                </label>
                <label>
                  <div className="stat-cell-label">Exp Return (%)</div>
                  <input className="input mono" type="number" step="0.5" min="1" max="30" required value={goalRate} onChange={(e) => setGoalRate(e.target.value)} />
                </label>
                <label>
                  <div className="stat-cell-label">Saved Now (₹)</div>
                  <input className="input mono" type="number" min="0" required value={goalSaved} onChange={(e) => setGoalSaved(e.target.value)} />
                </label>
                <button type="submit" className="btn btn-primary">Plan Goal</button>
              </form>

              {goals.length > 0 && (
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 10 }}>
                  {goals.map((g) => (
                    <div key={g.id} className="order-summary-box" style={{ margin: 0 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                        <strong style={{ fontSize: 13 }}>{g.goalName}</strong>
                        <span className="badge badge-neutral" style={{ fontSize: 10 }}>{g.category}</span>
                      </div>
                      <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                        Target {formatMoney(g.targetAmount)} in {g.targetYears}Y @ {g.expectedReturnPct}%
                      </div>
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 4 }}>
                        <span className="mono up-text" style={{ fontWeight: 700, fontSize: 12.5 }}>
                          Req SIP: {formatMoney(g.monthlySipContribution)}/mo
                        </span>
                        <div style={{ display: 'flex', gap: 5 }}>
                          <button
                            type="button"
                            className="btn btn-sm btn-primary"
                            onClick={() => {
                              setInvestMode('SIP');
                              setAmountStr(String(Math.max(500, g.monthlySipContribution)));
                            }}
                          >
                            Apply SIP
                          </button>
                          <button
                            type="button"
                            className="btn btn-sm"
                            onClick={async () => {
                              const next = await api.deleteGoal(g.id, userId);
                              setGoals(next);
                            }}
                          >
                            <Trash2 size={11} />
                          </button>
                        </div>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          </section>
        </div>

        {/* Right: Start SIP or Lumpsum Card */}
        <aside className="panel">
          <div className="panel-header">
            <div className="panel-title">
              <TrendingUp size={15} color="#00b386" /> Invest in Mutual Fund
            </div>
          </div>
          <form className="panel-body" onSubmit={handleInvestSubmit}>
            <div className="segmented" style={{ marginBottom: 12 }}>
              <button
                type="button"
                className={`seg-btn ${investMode === 'SIP' ? 'buy-active' : ''}`}
                onClick={() => setInvestMode('SIP')}
              >
                Monthly SIP
              </button>
              <button
                type="button"
                className={`seg-btn ${investMode === 'LUMPSUM' ? 'buy-active' : ''}`}
                onClick={() => setInvestMode('LUMPSUM')}
              >
                One-Time
              </button>
            </div>

            <label style={{ display: 'block', marginBottom: 10 }}>
              <div className="stat-cell-label" style={{ marginBottom: 4 }}>
                {investMode === 'SIP' ? 'Monthly SIP Amount (₹)' : 'One-Time Investment (₹)'}
              </div>
              <input
                className="input mono"
                type="number"
                min={100}
                step={100}
                required
                value={amountStr}
                onChange={(e) => setAmountStr(e.target.value)}
              />
            </label>

            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 12 }}>
              {[1000, 2500, 5000, 10000].map((amt) => (
                <button key={amt} type="button" className="btn btn-sm" onClick={() => setAmountStr(String(amt))}>
                  ₹{amt.toLocaleString('en-IN')}
                </button>
              ))}
            </div>

            {investMode === 'SIP' && (
              <>
                <label style={{ display: 'block', marginBottom: 10 }}>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>
                    <Calendar size={11} /> Monthly SIP Date (1–28)
                  </div>
                  <select
                    aria-label="SIP Day of Month"
                    className="select mono"
                    value={sipDay}
                    onChange={(e) => setSipDay(Number(e.target.value))}
                  >
                    {[1, 5, 10, 15, 20, 25].map((d) => (
                      <option key={d} value={d}>
                        {ORDINAL(d)} of every month
                      </option>
                    ))}
                  </select>
                </label>

                <label style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12, marginBottom: 10, cursor: 'pointer' }}>
                  <input
                    type="checkbox"
                    checked={payFirstNow}
                    onChange={(e) => setPayFirstNow(e.target.checked)}
                  />
                  <span>Pay 1st SIP installment immediately today</span>
                </label>
              </>
            )}

            <div className="order-summary-box">
              <div className="order-summary-row">
                <span style={{ color: 'var(--text-secondary)' }}>Live NAV</span>
                <span className="mono">₹{selectedFund ? selectedFund.nav.toFixed(4) : '0.00'}</span>
              </div>
              <div className="order-summary-row">
                <span style={{ color: 'var(--text-secondary)' }}>Est. Units</span>
                <span className="mono" style={{ fontWeight: 700 }}>
                  {selectedFund && selectedFund.nav > 0
                    ? (Number(amountStr || 0) / selectedFund.nav).toFixed(4)
                    : '0.0000'}
                </span>
              </div>
              <div className="order-summary-row">
                <span style={{ color: 'var(--text-secondary)' }}>Wallet Cash</span>
                <span className="mono">{formatMoney(cashBalance)}</span>
              </div>
            </div>

            <button
              type="submit"
              className="btn btn-up"
              style={{ width: '100%', padding: '11px 14px' }}
              disabled={busy || !selectedFund}
            >
              {busy
                ? 'Processing...'
                : investMode === 'SIP'
                  ? `Start SIP (₹${Number(amountStr || 0).toLocaleString('en-IN')}/mo)`
                  : `Invest ₹${Number(amountStr || 0).toLocaleString('en-IN')} Now`}
            </button>

            {actionErr && <div className="alert-error">{actionErr}</div>}
            {actionMsg && <div className="alert-success">{actionMsg}</div>}
          </form>
        </aside>
      </div>

      {/* Bottom: Active SIP Plans & Mutual Fund Holdings */}
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(360px, 1fr))', gap: 16 }}>
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Active &amp; Scheduled SIPs ({sips.length})</div>
          </div>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Mutual Fund</th>
                  <th>Monthly</th>
                  <th>Paid / Next</th>
                  <th>Status</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {sips.map((sip) => (
                  <tr key={sip.id}>
                    <td style={{ maxWidth: 210, overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      <div style={{ fontWeight: 600 }}>{sip.schemeName}</div>
                      <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>Every {ORDINAL(sip.sipDay)}</div>
                    </td>
                    <td className="mono" style={{ fontWeight: 700 }}>
                      {formatMoney(sip.monthlyAmount)}
                    </td>
                    <td className="mono" style={{ fontSize: 11.5 }}>
                      {sip.installmentsPaid} paid · {sip.nextRunDate}
                    </td>
                    <td>
                      <span
                        className={`badge ${
                          sip.status === 'ACTIVE'
                            ? 'badge-up'
                            : sip.status === 'PAUSED'
                              ? 'badge-warn'
                              : 'badge-down'
                        }`}
                      >
                        {sip.status}
                      </span>
                    </td>
                    <td>
                      <div style={{ display: 'flex', gap: 5 }}>
                        {sip.status === 'ACTIVE' && (
                          <>
                            <button
                              className="btn btn-sm btn-primary"
                              onClick={async () => {
                                setActionErr(null);
                                setActionMsg(null);
                                try {
                                  const updated = await api.executeSip(sip.id, userId);
                                  setActionMsg(`Paid SIP installment #${updated.installmentsPaid} for ${sip.schemeName}`);
                                  await onRefreshMfPortfolio();
                                } catch (err) {
                                  setActionErr(err instanceof Error ? err.message : 'Failed to execute SIP installment');
                                }
                              }}
                            >
                              Pay Now
                            </button>
                            <button
                              className="btn btn-sm"
                              title="Pause SIP"
                              onClick={async () => {
                                setActionErr(null);
                                try {
                                  await api.updateSipStatus(sip.id, userId, 'PAUSED');
                                  await onRefreshMfPortfolio();
                                } catch (err) {
                                  setActionErr(err instanceof Error ? err.message : 'Failed to pause SIP');
                                }
                              }}
                            >
                              <Pause size={12} />
                            </button>
                          </>
                        )}
                        {sip.status === 'PAUSED' && (
                          <button
                            className="btn btn-sm btn-up"
                            title="Resume SIP"
                            onClick={async () => {
                              setActionErr(null);
                              try {
                                await api.updateSipStatus(sip.id, userId, 'ACTIVE');
                                await onRefreshMfPortfolio();
                              } catch (err) {
                                setActionErr(err instanceof Error ? err.message : 'Failed to resume SIP');
                              }
                            }}
                          >
                            <Play size={12} />
                          </button>
                        )}
                        {sip.status !== 'CANCELLED' && (
                          <button
                            className="btn btn-sm btn-down"
                            title="Cancel SIP"
                            onClick={async () => {
                              setActionErr(null);
                              try {
                                await api.updateSipStatus(sip.id, userId, 'CANCELLED');
                                await onRefreshMfPortfolio();
                              } catch (err) {
                                setActionErr(err instanceof Error ? err.message : 'Failed to cancel SIP');
                              }
                            }}
                          >
                            <Trash2 size={12} />
                          </button>
                        )}
                      </div>
                    </td>
                  </tr>
                ))}
                {sips.length === 0 && (
                  <tr>
                    <td colSpan={5} style={{ textAlign: 'center', padding: 20, color: 'var(--text-muted)' }}>
                      No SIP plans started yet. Start a Monthly SIP above.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </section>

        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Mutual Fund Holdings ({mfHoldings.length})</div>
            <span className={`badge mono ${totalMfReturns >= 0 ? 'badge-up' : 'badge-down'}`}>
              Current: {formatMoney(totalMfCurrent)} ({formatSignedMoney(totalMfReturns)})
            </span>
          </div>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Fund Scheme</th>
                  <th>Units / Avg NAV</th>
                  <th>Current (Invested)</th>
                  <th>Returns</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                {mfHoldings.map((h) => {
                  const up = h.returnsAmount >= 0;
                  return (
                    <tr key={h.schemeCode}>
                      <td style={{ maxWidth: 200, overflow: 'hidden', textOverflow: 'ellipsis' }}>
                        <div style={{ fontWeight: 600 }}>{h.schemeName}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>{h.category}</div>
                      </td>
                      <td className="mono" style={{ fontSize: 11.5 }}>
                        {h.units.toFixed(3)} u · ₹{h.avgNav.toFixed(2)}
                      </td>
                      <td className="mono">
                        <div style={{ fontWeight: 700 }}>{formatMoney(h.currentValue)}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                          ({formatMoney(h.investedAmount)})
                        </div>
                      </td>
                      <td className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 700 }}>
                        {formatSignedMoney(h.returnsAmount)} ({formatPercent(h.returnsPercent)})
                      </td>
                      <td>
                        <button
                          className="btn btn-sm btn-down"
                          onClick={async () => {
                            setActionErr(null);
                            setActionMsg(null);
                            try {
                              await api.redeemMf(userId, h.schemeCode, h.units);
                              setActionMsg(`Redeemed all units of ${h.schemeName} into wallet cash`);
                              await onRefreshMfPortfolio();
                            } catch (err) {
                              setActionErr(err instanceof Error ? err.message : 'Redemption failed');
                            }
                          }}
                        >
                          Redeem All
                        </button>
                      </td>
                    </tr>
                  );
                })}
                {mfHoldings.length === 0 && (
                  <tr>
                    <td colSpan={5} style={{ textAlign: 'center', padding: 20, color: 'var(--text-muted)' }}>
                      No mutual fund units held yet.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </section>
      </div>
    </div>
  );
}

import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiRequestError, setAuthToken } from './api';
import { AdminConsoleView } from './components/AdminConsoleView';
import { DematOnboarding } from './components/DematOnboarding';
import { HoldingsView } from './components/HoldingsView';
import { MarketScreenerView } from './components/MarketScreenerView';
import { MutualFundsView } from './components/MutualFundsView';
import { OrderTicket } from './components/OrderTicket';
import { PriceChart } from './components/PriceChart';
import { StatementsAndOrdersView } from './components/StatementsAndOrdersView';
import { type MainNavView, TopBar } from './components/TopBar';
import { WatchlistPanel } from './components/WatchlistPanel';
import type {
  ChartRange,
  MarketFeedMode,
  MarketIndexQuote,
  MarketSessionStatus,
  MarketSnapshotPayload,
  MutualFundHolding,
  OrderSide,
  OrderType,
  OrderValidity,
  PortfolioHistoryPoint,
  PortfolioSummary,
  PriceAlert,
  PriceTick,
  ProductType,
  SipPlan,
  StockInsightsResponse,
  StockSnapshot,
  TransactionRecord,
  UserAccountSnapshot,
  WatchlistRecord,
} from './types';
import { cleanTicker, formatMoney } from './utils/format';

const ACTIVE_SESSION_KEY = 'apexgroww_active_user_id_v1';

export function App() {
  const [activeView, setActiveView] = useState<MainNavView>('explore');
  const [theme, setTheme] = useState<'light' | 'dark'>('light');

  const [stocks, setStocks] = useState<StockSnapshot[]>([]);
  const [indices, setIndices] = useState<MarketIndexQuote[]>([]);
  const [selectedSymbol, setSelectedSymbol] = useState<string>('RELIANCE.NS');
  const [selectedStockDetail, setSelectedStockDetail] = useState<StockSnapshot | undefined>(undefined);
  const [stockRange, setStockRange] = useState<ChartRange>('1D');
  const [stockHistory, setStockHistory] = useState<PriceTick[]>([]);
  const [insights, setInsights] = useState<StockInsightsResponse | null>(null);
  const [insightsLoading, setInsightsLoading] = useState<boolean>(false);

  const [running, setRunning] = useState<boolean>(true);
  const [feedMode, setFeedMode] = useState<MarketFeedMode>('REAL_LIVE');
  const [sessionStatus, setSessionStatus] = useState<MarketSessionStatus | null>(null);
  const [sseConnected, setSseConnected] = useState<boolean>(false);
  const [aiConfigured, setAiConfigured] = useState<boolean>(false);
  const [aiModelName, setAiModelName] = useState<string>('Gemini 3 Flash');
  const [copilotOpenSignal, setCopilotOpenSignal] = useState<number>(0);

  const [presetSide, setPresetSide] = useState<OrderSide | null>(null);
  const [presetOrderType, setPresetOrderType] = useState<OrderType | null>(null);
  const [preselectedMfCode, setPreselectedMfCode] = useState<string | null>(null);

  const [users, setUsers] = useState<UserAccountSnapshot[]>([]);
  const [activeUserId, setActiveUserId] = useState<number | null>(() => {
    try {
      const raw = localStorage.getItem(ACTIVE_SESSION_KEY);
      return raw ? Number(raw) : null;
    } catch {
      return null;
    }
  });
  const [authReady, setAuthReady] = useState<boolean>(false);
  const [forceOnboarding, setForceOnboarding] = useState<boolean>(false);

  const [portfolio, setPortfolio] = useState<PortfolioSummary | null>(null);
  const [watchlists, setWatchlists] = useState<WatchlistRecord[]>([]);
  const [mfHoldings, setMfHoldings] = useState<MutualFundHolding[]>([]);
  const [sips, setSips] = useState<SipPlan[]>([]);

  const [portfolioRange, setPortfolioRange] = useState<ChartRange>('1M');
  const [investmentHistory, setInvestmentHistory] = useState<PortfolioHistoryPoint[]>([]);
  const [investmentChartLoading, setInvestmentChartLoading] = useState<boolean>(false);
  const [transactions, setTransactions] = useState<TransactionRecord[]>([]);
  const [priceDirections, setPriceDirections] = useState<Record<string, 'up' | 'down' | null>>({});
  const [alertToasts, setAlertToasts] = useState<PriceAlert[]>([]);
  const [bootError, setBootError] = useState<string | null>(null);
  const [resetCurPw, setResetCurPw] = useState('');
  const [resetNewPw, setResetNewPw] = useState('');
  const [resetErr, setResetErr] = useState<string | null>(null);
  const [resetBusy, setResetBusy] = useState(false);

  const prevPricesRef = useRef<Record<string, number>>({});
  const prevVolumesRef = useRef<Record<string, number>>({});
  const selectedSymbolRef = useRef(selectedSymbol);
  const stockRangeRef = useRef(stockRange);
  const activeUserIdRef = useRef(activeUserId);

  selectedSymbolRef.current = selectedSymbol;
  stockRangeRef.current = stockRange;
  activeUserIdRef.current = activeUserId;

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
  }, [theme]);

  useEffect(() => {
    try {
      if (activeUserId && activeUserId > 0) {
        localStorage.setItem(ACTIVE_SESSION_KEY, String(activeUserId));
      } else {
        localStorage.removeItem(ACTIVE_SESSION_KEY);
      }
    } catch {
      // Ignore storage errors
    }
  }, [activeUserId]);

  const refreshInvestmentChart = useCallback(async (userId: number, range: ChartRange) => {
    setInvestmentChartLoading(true);
    try {
      const points = await api.getPortfolioChart(userId, range);
      setInvestmentHistory(points);
    } catch {
      // Ignore transient errors
    } finally {
      setInvestmentChartLoading(false);
    }
  }, []);

  const refreshMfPortfolio = useCallback(async (userId: number) => {
    try {
      const mf = await api.getMfPortfolio(userId);
      setMfHoldings(mf.holdings);
      setSips(mf.sips);
    } catch {
      // Ignore
    }
  }, []);

  const refreshAccountData = useCallback(
    async (userId: number) => {
      try {
        const [p, txs, userList, wls, mf] = await Promise.all([
          api.getPortfolio(userId),
          api.getTransactions(userId, 'ALL', 'ALL', 200),
          api.getUsers(),
          api.getWatchlists(userId),
          api.getMfPortfolio(userId),
        ]);
        setPortfolio(p);
        setTransactions(txs);
        setUsers(userList);
        setWatchlists(wls);
        setMfHoldings(mf.holdings);
        setSips(mf.sips);
        void refreshInvestmentChart(userId, portfolioRange);
      } catch (err) {
        if (err instanceof ApiRequestError && (err.status === 401 || err.status === 403)) {
          // Clear stale or invalid Bearer token/user selection so Demat login prompts cleanly
          setAuthToken(null);
          setActiveUserId(null);
          setPortfolio(null);
          setTransactions([]);
          setWatchlists([]);
          setMfHoldings([]);
          setSips([]);
        }
      }
    },
    [portfolioRange, refreshInvestmentChart]
  );

  const refreshStockDetail = useCallback(async (symbol: string, range: ChartRange) => {
    try {
      const detail = await api.getStockDetail(symbol, range);
      setSelectedStockDetail(detail.stock);
      setStockHistory(detail.history);
    } catch {
      // Ignore
    }
  }, []);

  const refreshInsights = useCallback(async (symbol: string) => {
    setInsights(null);
    setInsightsLoading(true);
    try {
      const data = await api.getStockInsights(symbol, true, activeUserIdRef.current ?? 0);
      if (selectedSymbolRef.current === symbol) {
        setInsights(data);
      }
    } catch {
      setInsights(null);
    } finally {
      setInsightsLoading(false);
    }
  }, []);

  // Initial load & strict Demat account check
  useEffect(() => {
    let mounted = true;
    async function init() {
      try {
        const [snap, userList, aiStat] = await Promise.all([
          api.getMarketSnapshot(),
          api.getUsers(),
          api.getAiStatus(),
        ]);
        if (!mounted) return;
        setBootError(null);
        setStocks(snap.stocks);
        setIndices(snap.indices ?? []);
        setRunning(snap.running);
        setFeedMode(snap.feedMode ?? 'REAL_LIVE');
        if (snap.sessionStatus) setSessionStatus(snap.sessionStatus);
        setAiConfigured(aiStat.configured);
        if (aiStat.activeModel) setAiModelName(aiStat.activeModel);

        const initialSym =
          snap.stocks.find((s) => s.symbol === 'RELIANCE.NS')?.symbol ?? snap.stocks[0]?.symbol ?? 'RELIANCE.NS';
        setSelectedSymbol(initialSym);
        void refreshStockDetail(initialSym, '1D');
        void refreshInsights(initialSym);

        setUsers(userList);
        const validSaved = userList.find((u) => u.id === activeUserIdRef.current);
        if (validSaved) {
          setActiveUserId(validSaved.id);
          await refreshAccountData(validSaved.id);
        } else {
          setActiveUserId(null);
        }
      } catch (err) {
        if (mounted) {
          setBootError(err instanceof Error ? err.message : 'Unable to connect to ApexGroww backend');
        }
      } finally {
        if (mounted) setAuthReady(true);
      }
    }
    void init();
    return () => {
      mounted = false;
    };
  }, [refreshAccountData, refreshStockDetail, refreshInsights]);

  useEffect(() => {
    if (selectedSymbol) {
      void refreshStockDetail(selectedSymbol, stockRange);
    }
  }, [selectedSymbol, stockRange, refreshStockDetail]);

  useEffect(() => {
    if (selectedSymbol) {
      void refreshInsights(selectedSymbol);
    }
  }, [selectedSymbol, refreshInsights]);

  useEffect(() => {
    if (activeUserId && activeUserId > 0) {
      void refreshAccountData(activeUserId);
    }
  }, [activeUserId, refreshAccountData]);

  useEffect(() => {
    if (activeUserId && activeUserId > 0) {
      void refreshInvestmentChart(activeUserId, portfolioRange);
    }
  }, [activeUserId, portfolioRange, refreshInvestmentChart]);

  // Real-time Server-Sent Events (SSE) stream
  useEffect(() => {
    const source = new EventSource('/api/stream');
    source.onopen = () => setSseConnected(true);
    source.onerror = () => setSseConnected(false);

    source.addEventListener('market-tick', (evt) => {
      setSseConnected(true);
      const payload = JSON.parse((evt as MessageEvent).data) as MarketSnapshotPayload;

      const dirs: Record<string, 'up' | 'down' | null> = {};
      const volDeltas: Record<string, number> = {};
      for (const s of payload.stocks) {
        const prev = prevPricesRef.current[s.symbol];
        if (prev !== undefined && s.currentPrice !== prev) {
          dirs[s.symbol] = s.currentPrice > prev ? 'up' : 'down';
        }
        prevPricesRef.current[s.symbol] = s.currentPrice;

        const prevVol = prevVolumesRef.current[s.symbol];
        volDeltas[s.symbol] = prevVol !== undefined ? Math.max(100, s.volume - prevVol) : 1500;
        prevVolumesRef.current[s.symbol] = s.volume;
      }

      setPriceDirections(dirs);
      setStocks(payload.stocks);
      if (payload.indices) setIndices(payload.indices);
      setRunning(payload.running);
      if (payload.feedMode) setFeedMode(payload.feedMode);
      if (payload.sessionStatus) setSessionStatus(payload.sessionStatus);

      const selSym = selectedSymbolRef.current;
      const activeStock = payload.stocks.find((s) => s.symbol === selSym);
      const activeIdx = !activeStock ? payload.indices?.find((i) => i.symbol === selSym) : undefined;

      if (activeStock) {
        setSelectedStockDetail(activeStock);
        const deltaVol = volDeltas[activeStock.symbol] ?? 1500;
        setStockHistory((prevHist) => {
          if (!prevHist.length) return prevHist;
          const last = prevHist[prevHist.length - 1];
          const lastSec = Math.floor(new Date(last.timestamp).getTime() / 1000);
          const nextSec = Math.floor(new Date(activeStock.updatedAt).getTime() / 1000);
          if (last && last.close === activeStock.currentPrice && nextSec <= lastSec) {
            return prevHist;
          }
          if (stockRangeRef.current === '1D' && nextSec > lastSec) {
            const open = last ? last.close : activeStock.currentPrice;
            const nextTick: PriceTick = {
              timestamp: activeStock.updatedAt,
              open,
              high: Math.max(open, activeStock.currentPrice),
              low: Math.min(open, activeStock.currentPrice),
              close: activeStock.currentPrice,
              volume: deltaVol,
            };
            return [...prevHist.slice(-179), nextTick];
          }
          // On 1W/1M/1Y/5Y or same-second updates, keep the final bar live at current market/simulated price
          const updatedLast: PriceTick = {
            ...last,
            high: Math.max(last.high, activeStock.currentPrice),
            low: Math.min(last.low, activeStock.currentPrice),
            close: activeStock.currentPrice,
            volume: last.volume + deltaVol,
          };
          return [...prevHist.slice(0, -1), updatedLast];
        });
      } else if (activeIdx) {
        setSelectedStockDetail((prevDetail) =>
          prevDetail && prevDetail.symbol === activeIdx.symbol
            ? {
                ...prevDetail,
                currentPrice: activeIdx.value,
                changeAmount: activeIdx.changeAmount,
                changePercent: activeIdx.changePercent,
                dayHigh: Math.max(prevDetail.dayHigh, activeIdx.value),
                dayLow: Math.min(prevDetail.dayLow, activeIdx.value),
                updatedAt: activeIdx.updatedAt,
              }
            : prevDetail
        );
        setStockHistory((prevHist) => {
          if (!prevHist.length) return prevHist;
          const last = prevHist[prevHist.length - 1];
          const lastSec = Math.floor(new Date(last.timestamp).getTime() / 1000);
          const nextSec = Math.floor(new Date(activeIdx.updatedAt).getTime() / 1000);
          if (stockRangeRef.current === '1D' && nextSec > lastSec) {
            return [
              ...prevHist.slice(-179),
              {
                timestamp: activeIdx.updatedAt,
                open: last.close,
                high: Math.max(last.close, activeIdx.value),
                low: Math.min(last.close, activeIdx.value),
                close: activeIdx.value,
                volume: 0,
              },
            ];
          }
          return [
            ...prevHist.slice(0, -1),
            {
              ...last,
              high: Math.max(last.high, activeIdx.value),
              low: Math.min(last.low, activeIdx.value),
              close: activeIdx.value,
            },
          ];
        });
      }

      setPortfolio((prevPort) => {
        if (!prevPort) return prevPort;
        const quoteMap = new Map(payload.stocks.map((s) => [s.symbol, s]));
        let invested = 0;
        let totalDayChange = 0;
        let prevDayPortfolio = 0;
        const updatedPositions = prevPort.positions.map((pos) => {
          const q = quoteMap.get(pos.symbol);
          const price = q ? q.currentPrice : pos.currentPrice;
          const prevClose = q ? q.previousClose : price;
          const companyDayDiff = q ? q.changeAmount : 0;
          const marketValue = Number((price * pos.quantity).toFixed(2));
          const unrealizedPnl = Number((marketValue - pos.totalCost).toFixed(2));
          const unrealizedPnlPercent =
            pos.totalCost > 0 ? Number(((unrealizedPnl * 100) / pos.totalCost).toFixed(2)) : 0;
          const dayChangeValue = Number((companyDayDiff * pos.quantity).toFixed(2));
          invested += marketValue;
          totalDayChange += dayChangeValue;
          prevDayPortfolio += prevClose * pos.quantity;
          return {
            ...pos,
            currentPrice: price,
            marketValue,
            unrealizedPnl,
            unrealizedPnlPercent,
            dayChangeValue,
          };
        });
        const totalEquity = Number((prevPort.cashBalance + invested).toFixed(2));
        const totalUnrealizedPnl = Number((invested - prevPort.totalCostBasis).toFixed(2));
        const totalUnrealizedPnlPercent =
          prevPort.totalCostBasis > 0
            ? Number(((totalUnrealizedPnl * 100) / prevPort.totalCostBasis).toFixed(2))
            : 0;
        const dayChangePercent =
          prevDayPortfolio > 0 ? Number(((totalDayChange * 100) / prevDayPortfolio).toFixed(2)) : 0;
        return {
          ...prevPort,
          investedValue: Number(invested.toFixed(2)),
          totalEquity,
          totalUnrealizedPnl,
          totalUnrealizedPnlPercent,
          dayChangeValue: Number(totalDayChange.toFixed(2)),
          dayChangePercent,
          positions: updatedPositions,
        };
      });
    });

    source.addEventListener('trade-executed', (evt) => {
      const tx = JSON.parse((evt as MessageEvent).data) as TransactionRecord;
      if (tx.userId === activeUserIdRef.current && activeUserIdRef.current) {
        void refreshAccountData(activeUserIdRef.current);
      }
    });

    source.addEventListener('price-alert', (evt) => {
      const al = JSON.parse((evt as MessageEvent).data) as PriceAlert;
      if (al.userId === activeUserIdRef.current) {
        setAlertToasts((prev) => [al, ...prev.slice(0, 3)]);
      }
    });

    return () => {
      source.close();
    };
  }, [refreshAccountData]);

  const activeUser = users.find((u) => u.id === activeUserId) ?? null;
  const selectedStock =
    (selectedStockDetail?.symbol === selectedSymbol ? selectedStockDetail : undefined) ??
    stocks.find((s) => s.symbol === selectedSymbol) ??
    stocks[0];

  async function handleControl(body: Parameters<typeof api.controlMarket>[0]) {
    const updated = await api.controlMarket(body);
    setStocks(updated.stocks);
    if (updated.indices) setIndices(updated.indices);
    setRunning(updated.running);
    if (updated.feedMode) setFeedMode(updated.feedMode);
    if (updated.sessionStatus) setSessionStatus(updated.sessionStatus);
  }

  async function handleCreateDemat(payload: {
    username: string;
    displayName: string;
    panNumber?: string;
    phone?: string;
    email?: string;
    consentGiven?: boolean;
    password: string;
    initialCash: number;
    otpChallengeId?: string;
    otpCode?: string;
  }) {
    const created = await api.createUser(payload);
    const list = await api.getUsers();
    setUsers(list);
    setActiveUserId(created.id);
    setForceOnboarding(false);
    await refreshAccountData(created.id);
  }

  async function handleLoginDemat(username: string, password: string) {
    const loggedIn = await api.loginUser(username, password);
    const list = await api.getUsers();
    setUsers(list);
    setActiveUserId(loggedIn.id);
    setForceOnboarding(false);
    await refreshAccountData(loggedIn.id);
  }

  async function handlePickSearchStock(symbol: string) {
    const tracked = await api.trackStock(symbol);
    const snap = await api.getMarketSnapshot();
    setStocks(snap.stocks);
    setSelectedSymbol(tracked.symbol);
    setStockRange('1D');
  }

  async function handlePlaceOrder(payload: {
    symbol: string;
    side: OrderSide;
    orderType: OrderType;
    productType: ProductType;
    validity: OrderValidity;
    quantity: number;
    limitPrice: number | null;
  }) {
    if (!activeUser) throw new Error('Please sign in to your Demat account first');
    const tx = await api.placeOrder({
      userId: activeUser.id,
      ...payload,
    });
    await refreshAccountData(activeUser.id);
    return tx;
  }

  async function handleDepositCash(amount: number) {
    if (!activeUser) return;
    await api.depositCash(activeUser.id, amount);
    await refreshAccountData(activeUser.id);
  }

  async function handleWithdrawCash(amount: number, challengeId: string, otpCode: string) {
    if (!activeUser) return;
    await api.withdrawCash(activeUser.id, amount, challengeId, otpCode);
    await refreshAccountData(activeUser.id);
  }

  async function handleModifyOrder(orderId: number, quantity: number, limitPrice: number | null) {
    if (!activeUser) return;
    await api.modifyOrder(orderId, activeUser.id, quantity, limitPrice);
    await refreshAccountData(activeUser.id);
  }

  async function handleSquareOffMis() {
    const res = await api.squareOffMis();
    if (activeUser) await refreshAccountData(activeUser.id);
    return res;
  }

  async function handleCreatePriceAlert(
    symbol: string, conditionType: 'ABOVE' | 'BELOW' | 'PCT_CHANGE', targetValue: number
  ) {
    if (!activeUser) return;
    await api.createPriceAlert({ userId: activeUser.id, symbol, conditionType, targetValue });
  }

  async function handleQuickSellAll(symbol: string, quantity: number) {
    if (!activeUser) return;
    const isClosed = feedMode === 'REAL_LIVE' && !(sessionStatus?.exchangeOpen ?? true);
    await api.placeOrder({
      userId: activeUser.id,
      symbol,
      side: 'SELL',
      orderType: isClosed ? 'AMO' : 'MARKET',
      quantity,
      limitPrice: null,
    });
    await refreshAccountData(activeUser.id);
  }

  async function handleCancelOrder(orderId: number) {
    if (!activeUser) return;
    await api.cancelOrder(orderId, activeUser.id);
    await refreshAccountData(activeUser.id);
  }

  async function handleExecuteAmoQueue() {
    if (!activeUser) return [];
    const executed = await api.executeAmoOrders(activeUser.id);
    await refreshAccountData(activeUser.id);
    return executed;
  }

  async function handleImportStocksCsv(csvContent: string) {
    const res = await api.importStocksCsv(csvContent);
    const snap = await api.getMarketSnapshot();
    setStocks(snap.stocks);
    if (res.stocks[0]) {
      setSelectedSymbol(res.stocks[0].symbol);
    }
    return res.importedCount;
  }

  async function handleCreateWatchlist(name: string) {
    if (!activeUser) return;
    await api.createWatchlist(activeUser.id, name);
    const lists = await api.getWatchlists(activeUser.id);
    setWatchlists(lists);
  }

  async function handleSaveToWatchlist(watchlistId: number, symbol: string, add: boolean) {
    if (!activeUser) return;
    const lists = add
      ? await api.addToWatchlist(watchlistId, activeUser.id, symbol)
      : await api.removeFromWatchlist(watchlistId, activeUser.id, symbol);
    setWatchlists(lists);
  }

  async function handleDeleteWatchlist(watchlistId: number) {
    if (!activeUser) return;
    const lists = await api.deleteWatchlist(watchlistId, activeUser.id);
    setWatchlists(lists);
  }

  if (!authReady) {
    return (
      <div className="app-shell" style={{ display: 'grid', placeItems: 'center', minHeight: '100vh' }}>
        <div style={{ textAlign: 'center', color: 'var(--text-secondary)' }}>
          Loading ApexGroww Demat Platform...
        </div>
      </div>
    );
  }

  if (!activeUser || forceOnboarding) {
    return (
      <DematOnboarding
        existingUsers={forceOnboarding ? [] : users}
        indices={indices}
        onCancel={activeUser && forceOnboarding ? () => setForceOnboarding(false) : undefined}
        onCreateDemat={handleCreateDemat}
        onLoginDemat={handleLoginDemat}
      />
    );
  }

  if (activeUser.mustChangePassword) {
    return (
      <div className="app-shell" style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 24 }}>
        <section className="panel" style={{ maxWidth: 440, width: '100%' }}>
          <div className="panel-header">
            <div className="panel-title">Security Update Required (@{activeUser.username})</div>
          </div>
          <form
            className="panel-body"
            style={{ display: 'flex', flexDirection: 'column', gap: 12 }}
            onSubmit={async (e) => {
              e.preventDefault();
              setResetErr(null);
              setResetBusy(true);
              try {
                await api.changePassword(activeUser.id, resetCurPw, resetNewPw);
                setResetCurPw('');
                setResetNewPw('');
                await refreshAccountData(activeUser.id);
              } catch (err) {
                setResetErr(err instanceof Error ? err.message : 'Unable to update password');
              } finally {
                setResetBusy(false);
              }
            }}
          >
            <div style={{ fontSize: 13, color: 'var(--text-secondary)', lineHeight: 1.5 }}>
              This legacy account used a temporary migration credential. You must set a new unique strong password (8+ characters with letters &amp; digits) before trading.
            </div>
            <input
              className="input"
              type="password"
              required
              placeholder="Current / temporary password"
              value={resetCurPw}
              onChange={(e) => setResetCurPw(e.target.value)}
            />
            <input
              className="input"
              type="password"
              required
              minLength={8}
              placeholder="New password (8+ strong chars)"
              value={resetNewPw}
              onChange={(e) => setResetNewPw(e.target.value)}
            />
            {resetErr && <div className="alert-error">{resetErr}</div>}
            <div style={{ display: 'flex', gap: 8 }}>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  void api.logoutUser();
                  setActiveUserId(null);
                  setPortfolio(null);
                }}
              >
                Sign Out
              </button>
              <button type="submit" className="btn btn-primary" style={{ flex: 1 }} disabled={resetBusy}>
                {resetBusy ? 'Updating...' : 'Set New Password & Continue'}
              </button>
            </div>
          </form>
        </section>
      </div>
    );
  }

  return (
    <div className="app-shell">
      <TopBar
        activeView={activeView}
        onChangeView={setActiveView}
        indices={indices}
        selectedSymbol={selectedSymbol}
        onSelectIndex={(sym) => {
          setSelectedSymbol(sym);
        }}
        feedMode={feedMode}
        sessionStatus={sessionStatus}
        sseConnected={sseConnected}
        theme={theme}
        onToggleTheme={() => setTheme((t) => (t === 'light' ? 'dark' : 'light'))}
        activeUser={activeUser}
        aiConfigured={aiConfigured}
        aiModelName={aiModelName}
        selectedStock={selectedStock}
        portfolio={portfolio}
        mfHoldings={mfHoldings}
        copilotOpenSignal={copilotOpenSignal}
        onToggleFeedMode={async (mode) => {
          await handleControl({ feedMode: mode, running: true });
          void refreshStockDetail(selectedSymbolRef.current, stockRangeRef.current);
          if (activeUserIdRef.current) {
            void refreshInvestmentChart(activeUserIdRef.current, portfolioRange);
          }
        }}
        onDepositCash={handleDepositCash}
        onWithdrawCash={handleWithdrawCash}
        onPickSearchStock={handlePickSearchStock}
        onLogout={() => {
          void api.logoutUser();
          setActiveUserId(null);
          setPortfolio(null);
          setTransactions([]);
          setForceOnboarding(false);
        }}
        onOpenNewDemat={() => setForceOnboarding(true)}
        onAccountUpdated={async () => {
          await refreshAccountData(activeUser.id);
        }}
        onAccountDeleted={() => {
          setActiveUserId(null);
          setPortfolio(null);
          setTransactions([]);
          setUsers((prev) => prev.filter((u) => u.id !== activeUser.id));
        }}
        positionsCount={portfolio?.positions.length ?? 0}
        mfCount={mfHoldings.length}
        pendingCount={portfolio?.pendingOrders.length ?? 0}
      />

      {alertToasts.length > 0 && (
        <div style={{ margin: '10px 22px 0', display: 'flex', flexDirection: 'column', gap: 6 }}>
          {alertToasts.map((al) => (
            <div
              key={al.id}
              className="alert-success"
              style={{ marginTop: 0, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}
            >
              <span>
                Price Alert Triggered: <strong>{cleanTicker(al.symbol)}</strong> ({al.conditionType}{' '}
                {al.targetValue}) reached <strong>{formatMoney(al.triggeredPrice)}</strong>!
              </span>
              <button
                type="button"
                className="btn btn-sm btn-ghost"
                onClick={() => setAlertToasts((prev) => prev.filter((x) => x.id !== al.id))}
              >
                Dismiss
              </button>
            </div>
          ))}
        </div>
      )}

      {bootError && (
        <div className="alert-error" style={{ margin: '12px 22px 0' }}>
          Backend connection error: {bootError}
        </div>
      )}

      <main className="main-container">
        {activeView === 'explore' && (
          <div className="terminal-grid">
            <WatchlistPanel
              stocks={stocks}
              selectedSymbol={selectedSymbol}
              priceDirectionMap={priceDirections}
              watchlists={watchlists}
              onCreateWatchlist={handleCreateWatchlist}
              onDeleteWatchlist={handleDeleteWatchlist}
              onRemoveFromWatchlist={(wlId, sym) => handleSaveToWatchlist(wlId, sym, false)}
              onSelectSymbol={(sym) => {
                setSelectedSymbol(sym);
                setPresetSide(null);
                setPresetOrderType(null);
              }}
              onImportStocksCsv={handleImportStocksCsv}
            />

            <div className="center-stack">
              <PriceChart
                stock={selectedStock}
                history={stockHistory}
                chartRange={stockRange}
                theme={theme}
                insights={insights}
                insightsLoading={insightsLoading}
                watchlists={watchlists}
                onChangeRange={setStockRange}
                onSaveToWatchlist={handleSaveToWatchlist}
                onCreateWatchlist={handleCreateWatchlist}
                onCreatePriceAlert={handleCreatePriceAlert}
                onOpenAiCopilot={() => setCopilotOpenSignal((c) => c + 1)}
              />
            </div>

            <OrderTicket
              stock={selectedStock}
              portfolio={portfolio}
              marketRunning={running}
              feedMode={feedMode}
              sessionStatus={sessionStatus}
              presetSide={presetSide}
              presetOrderType={presetOrderType}
              onOpenIndexFund={(code) => {
                setPreselectedMfCode(code);
                setActiveView('mutualfunds');
              }}
              onPlaceOrder={handlePlaceOrder}
            />
          </div>
        )}

        {activeView === 'screener' && (
          <MarketScreenerView
            onSelectAndTrade={(sym) => {
              setSelectedSymbol(sym);
              setPresetSide(null);
              setPresetOrderType(null);
              setActiveView('explore');
            }}
            onRefreshAccount={() => refreshAccountData(activeUser.id)}
          />
        )}

        {activeView === 'mutualfunds' && (
          <MutualFundsView
            userId={activeUser.id}
            cashBalance={activeUser.cashBalance}
            theme={theme}
            mfHoldings={mfHoldings}
            sips={sips}
            preselectedSchemeCode={preselectedMfCode}
            onRefreshMfPortfolio={async () => {
              await Promise.all([refreshAccountData(activeUser.id), refreshMfPortfolio(activeUser.id)]);
            }}
          />
        )}

        {activeView === 'holdings' && (
          <HoldingsView
            userId={activeUser.id}
            portfolio={portfolio}
            mfHoldings={mfHoldings}
            stocks={stocks}
            investmentHistory={investmentHistory}
            chartRange={portfolioRange}
            theme={theme}
            chartLoading={investmentChartLoading}
            onChangeRange={setPortfolioRange}
            onTradeStock={(sym) => {
              setSelectedSymbol(sym);
              setPresetSide(null);
              setPresetOrderType(null);
              setActiveView('explore');
            }}
            onSetGttStopLoss={(sym) => {
              setSelectedSymbol(sym);
              setPresetSide('SELL');
              setPresetOrderType('STOP_LOSS');
              setActiveView('explore');
            }}
            onQuickSellAll={handleQuickSellAll}
            onOpenStatements={() => setActiveView('statements')}
            onOpenMutualFunds={() => setActiveView('mutualfunds')}
          />
        )}

        {activeView === 'statements' && (
          <StatementsAndOrdersView
            userId={activeUser.id}
            portfolio={portfolio}
            transactions={transactions}
            stocks={stocks}
            onCancelOrder={handleCancelOrder}
            onModifyOrder={handleModifyOrder}
            onExecuteAmoQueue={handleExecuteAmoQueue}
            onSquareOffMis={handleSquareOffMis}
            onDownloadStatement={(params) =>
              api.downloadStatement({
                userId: activeUser.id,
                ...params,
              })
            }
          />
        )}

        {activeView === 'admin' && activeUser.role === 'ADMIN' && (
          <AdminConsoleView onRefreshAccount={() => refreshAccountData(activeUser.id)} />
        )}
      </main>

      <footer className="legal-footer">
        <span>
          <strong>ApexGroww Paper Trading &amp; Educational Platform</strong> · Delayed exchange quotes may apply · Virtual wallet, simulated brokerage/STT/GST, and FIFO tax estimates are not SEBI-registered investment advice.
        </span>
        <span className="mono">PBKDF2 Auth · HikariCP/JDBC · AMFI + NSE/BSE Feeds</span>
      </footer>
    </div>
  );
}

export default App;

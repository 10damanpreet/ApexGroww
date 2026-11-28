import {
  Bell,
  Briefcase,
  Compass,
  Download,
  FileSpreadsheet,
  History,
  Key,
  Layers,
  LogOut,
  Moon,
  Search,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Sun,
  Trash2,
  TrendingUp,
  UserPlus,
  Wallet,
  Zap,
} from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { api } from '../api';
import type {
  AlertNotification,
  CopilotAnswer,
  MarketFeedMode,
  MarketIndexQuote,
  MarketSessionStatus,
  MutualFundHolding,
  PortfolioSummary,
  SecurityAuditEntry,
  StockSearchResult,
  StockSnapshot,
  UserAccountSnapshot,
} from '../types';
import { cleanTicker, formatDateTime, formatMoney, formatNumber, formatPercent } from '../utils/format';

export type MainNavView = 'explore' | 'screener' | 'mutualfunds' | 'holdings' | 'statements' | 'admin';

interface TopBarProps {
  activeView: MainNavView;
  onChangeView: (view: MainNavView) => void;
  indices: MarketIndexQuote[];
  selectedSymbol: string;
  onSelectIndex: (symbol: string) => void;
  feedMode: MarketFeedMode;
  sessionStatus: MarketSessionStatus | null;
  sseConnected: boolean;
  theme: 'light' | 'dark';
  onToggleTheme: () => void;
  activeUser: UserAccountSnapshot;
  aiConfigured: boolean;
  aiModelName?: string;
  selectedStock?: StockSnapshot;
  portfolio: PortfolioSummary | null;
  mfHoldings: MutualFundHolding[];
  copilotOpenSignal?: number;
  onToggleFeedMode: (mode: MarketFeedMode) => void;
  onDepositCash: (amount: number) => Promise<void>;
  onWithdrawCash: (amount: number, challengeId: string, otpCode: string) => Promise<void>;
  onPickSearchStock: (symbol: string) => Promise<void>;
  onLogout: () => void;
  onOpenNewDemat: () => void;
  onAccountUpdated?: () => Promise<void>;
  onAccountDeleted?: () => void;
  positionsCount: number;
  mfCount: number;
  pendingCount: number;
}

export function TopBar({
  activeView,
  onChangeView,
  indices,
  selectedSymbol,
  onSelectIndex,
  feedMode,
  sessionStatus,
  sseConnected,
  theme,
  onToggleTheme,
  activeUser,
  aiConfigured,
  aiModelName,
  selectedStock,
  portfolio,
  mfHoldings,
  copilotOpenSignal,
  onToggleFeedMode,
  onDepositCash,
  onWithdrawCash,
  onPickSearchStock,
  onLogout,
  onOpenNewDemat,
  onAccountUpdated,
  onAccountDeleted,
  positionsCount,
  mfCount,
  pendingCount,
}: TopBarProps) {
  const [searchQuery, setSearchQuery] = useState('');
  const [searchResults, setSearchResults] = useState<StockSearchResult[]>([]);
  const [searchOpen, setSearchOpen] = useState(false);
  const [searching, setSearching] = useState(false);
  const [pickingSymbol, setPickingSymbol] = useState<string | null>(null);
  const searchBoxRef = useRef<HTMLDivElement>(null);

  const [showProfileMenu, setShowProfileMenu] = useState(false);
  const profileMenuRef = useRef<HTMLDivElement>(null);

  const [showDepositModal, setShowDepositModal] = useState(false);
  const [walletTab, setWalletTab] = useState<'deposit' | 'withdraw'>('deposit');
  const [depositAmt, setDepositAmt] = useState('50000');
  const [wdChallengeId, setWdChallengeId] = useState('');
  const [wdOtpCode, setWdOtpCode] = useState('');
  const [wdHint, setWdHint] = useState<string | null>(null);
  const [modalError, setModalError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const [showAuditModal, setShowAuditModal] = useState(false);
  const [auditLogs, setAuditLogs] = useState<SecurityAuditEntry[]>([]);

  const [showPasswordModal, setShowPasswordModal] = useState(false);
  const [curPw, setCurPw] = useState('');
  const [nextPw, setNextPw] = useState('');

  const [showAlertsOutbox, setShowAlertsOutbox] = useState(false);
  const [outboxItems, setOutboxItems] = useState<AlertNotification[]>([]);
  const [pushStatus, setPushStatus] = useState<string | null>(null);

  const [showAdminActivateModal, setShowAdminActivateModal] = useState(false);
  const [adminInviteInput, setAdminInviteInput] = useState('');

  const [showDeleteModal, setShowDeleteModal] = useState(false);
  const [deletePw, setDeletePw] = useState('');

  const [accountToast, setAccountToast] = useState<string | null>(null);
  const [accountErr, setAccountErr] = useState<string | null>(null);

  const [showAiModal, setShowAiModal] = useState(false);
  const [aiQuestion, setAiQuestion] = useState('');
  const [aiAnswer, setAiAnswer] = useState<CopilotAnswer | null>(null);
  const [aiBusy, setAiBusy] = useState(false);

  async function runCopilotQuery(q: string) {
    setAiBusy(true);
    try {
      const res = await api.askCopilot({
        userId: activeUser.id,
        symbol: selectedStock?.symbol,
        question: q,
      });
      setAiAnswer(res);
    } catch {
      // Keep previous answer if error
    } finally {
      setAiBusy(false);
    }
  }

  useEffect(() => {
    if (copilotOpenSignal && copilotOpenSignal > 0) {
      setShowAiModal(true);
      void runCopilotQuery(
        selectedStock
          ? `Analyze ${selectedStock.companyName} (${selectedStock.symbol}) results, technicals, support/resistance, and risk.`
          : 'Review my portfolio and market outlook.'
      );
    }
  }, [copilotOpenSignal]);

  useEffect(() => {
    function handleOutsideClick(e: MouseEvent) {
      if (searchBoxRef.current && !searchBoxRef.current.contains(e.target as Node)) {
        setSearchOpen(false);
      }
      if (profileMenuRef.current && !profileMenuRef.current.contains(e.target as Node)) {
        setShowProfileMenu(false);
      }
    }
    document.addEventListener('mousedown', handleOutsideClick);
    return () => document.removeEventListener('mousedown', handleOutsideClick);
  }, []);

  useEffect(() => {
    const q = searchQuery.trim();
    if (!q) {
      setSearchResults([]);
      return;
    }
    const timer = setTimeout(async () => {
      setSearching(true);
      try {
        const res = await api.searchStocks(q);
        setSearchResults(res);
        setSearchOpen(true);
      } catch {
        setSearchResults([]);
      } finally {
        setSearching(false);
      }
    }, 260);
    return () => clearTimeout(timer);
  }, [searchQuery]);

  async function handleSelectResult(sym: string) {
    setPickingSymbol(sym);
    try {
      await onPickSearchStock(sym);
      setSearchOpen(false);
      setSearchQuery('');
      onChangeView('explore');
    } finally {
      setPickingSymbol(null);
    }
  }

  async function handleDepositSubmit(e: React.FormEvent) {
    e.preventDefault();
    setModalError(null);
    setBusy(true);
    try {
      if (walletTab === 'deposit') {
        await onDepositCash(Number(depositAmt));
      } else {
        await onWithdrawCash(Number(depositAmt), wdChallengeId, wdOtpCode);
      }
      setShowDepositModal(false);
      setWdChallengeId('');
      setWdOtpCode('');
      setWdHint(null);
    } catch (err) {
      setModalError(err instanceof Error ? err.message : 'Wallet transaction failed');
    } finally {
      setBusy(false);
    }
  }

  async function handleRequestWithdrawOtp() {
    setModalError(null);
    setBusy(true);
    try {
      const otp = await api.requestOtp(activeUser.phone || '', 'WITHDRAW', activeUser.id);
      setWdChallengeId(otp.challengeId);
      setWdHint(`2FA Withdrawal OTP sent to registered mobile (Sandbox preview code: ${otp.sandboxHint})`);
    } catch (err) {
      setModalError(err instanceof Error ? err.message : 'Failed sending withdrawal OTP');
    } finally {
      setBusy(false);
    }
  }

  async function openSecurityAuditModal() {
    setShowProfileMenu(false);
    setShowAuditModal(true);
    try {
      const logs = await api.getSecurityAudit(activeUser.id, 40);
      setAuditLogs(logs);
    } catch {
      setAuditLogs([]);
    }
  }

  const exchangeOpen = sessionStatus?.exchangeOpen ?? true;

  return (
    <>
      <header className="groww-header">
        <div className="brand-group">
          <div className="brand-logo">AG</div>
          <div>
            <div className="brand-title">ApexGroww</div>
            <div className="brand-sub">Stocks · Mutual Funds · Demat</div>
          </div>
        </div>

        {/* Groww Global Stock Search */}
        <div className="search-wrapper" ref={searchBoxRef}>
          <Search
            size={15}
            style={{
              position: 'absolute',
              left: 11,
              top: '50%',
              transform: 'translateY(-50%)',
              color: 'var(--text-muted)',
            }}
          />
          <input
            className="input"
            style={{ paddingLeft: 34, borderRadius: 10 }}
            placeholder="Search stocks (e.g. Reliance, Tata, Zomato, HDFC)..."
            value={searchQuery}
            onFocus={() => {
              if (searchResults.length > 0) setSearchOpen(true);
            }}
            onChange={(e) => setSearchQuery(e.target.value)}
          />
          {searchOpen && (
            <div className="search-dropdown">
              {searching && (
                <div style={{ padding: 12, fontSize: 12, color: 'var(--text-muted)' }}>
                  Searching NSE / BSE / Global equities...
                </div>
              )}
              {!searching && searchResults.length === 0 && (
                <div style={{ padding: 12, fontSize: 12, color: 'var(--text-muted)' }}>
                  No matching stocks found for &quot;{searchQuery}&quot;.
                </div>
              )}
              {searchResults.map((item) => (
                <button
                  key={item.symbol}
                  type="button"
                  className="search-item"
                  disabled={pickingSymbol === item.symbol}
                  onClick={() => void handleSelectResult(item.symbol)}
                >
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontWeight: 700 }}>
                      {cleanTicker(item.symbol)}{' '}
                      <span className="badge badge-neutral mono" style={{ fontSize: 10 }}>
                        {item.exchange}
                      </span>
                    </div>
                    <div
                      style={{
                        fontSize: 11.5,
                        color: 'var(--text-secondary)',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {item.longName || item.shortName}
                    </div>
                  </div>
                  <span className="badge badge-up">
                    {pickingSymbol === item.symbol
                      ? 'Loading...'
                      : item.trackedLocally
                        ? 'View'
                        : '+ Add & Trade'}
                  </span>
                </button>
              ))}
            </div>
          )}
        </div>

        {/* Wallet, AI Status, Demat Profile Menu & Theme */}
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <button
            className="btn btn-sm"
            style={{ borderColor: aiConfigured ? 'var(--up-border)' : undefined, background: aiConfigured ? 'var(--brand-soft)' : undefined }}
            onClick={() => {
              setShowAiModal(true);
              if (!aiAnswer && !aiBusy) {
                void runCopilotQuery(
                  selectedStock
                    ? `Analyze ${selectedStock.companyName} (${selectedStock.symbol}) financial results, technicals, and key catalysts.`
                    : 'Review my Demat portfolio and suggest next investment actions.'
                );
              }
            }}
            title="Open Gemini AI Stock & Wealth Copilot"
          >
            <Sparkles size={13} color="#00b386" />
            Gemini AI Copilot
          </button>

          <button
            className="btn btn-sm btn-primary"
            onClick={() => {
              setModalError(null);
              setShowDepositModal(true);
            }}
          >
            <Wallet size={13} /> + Money ({formatMoney(activeUser.cashBalance)})
          </button>

          <div style={{ position: 'relative' }} ref={profileMenuRef}>
            <button className="btn btn-sm" onClick={() => setShowProfileMenu((v) => !v)} style={{ gap: 7 }}>
              <ShieldCheck size={14} color="#00b386" />
              <span style={{ fontWeight: 700 }}>{activeUser.displayName}</span>
            </button>

            {showProfileMenu && (
              <div className="search-dropdown" style={{ left: 'auto', right: 0, width: 290, padding: 14 }}>
                <div style={{ fontWeight: 700, fontSize: 14 }}>{activeUser.displayName}</div>
                <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 2 }}>
                  @{activeUser.username}
                </div>

                <div className="order-summary-box" style={{ margin: '10px 0' }}>
                  <div className="order-summary-row">
                    <span style={{ color: 'var(--text-muted)' }}>Demat BO ID</span>
                    <span className="mono" style={{ fontWeight: 600 }}>
                      {activeUser.dematId || '12081600000001'}
                    </span>
                  </div>
                  <div className="order-summary-row">
                    <span style={{ color: 'var(--text-muted)' }}>PAN</span>
                    <span className="mono">{activeUser.panNumber || 'VERIFIED'}</span>
                  </div>
                  <div className="order-summary-row">
                    <span style={{ color: 'var(--text-muted)' }}>Mobile</span>
                    <span className="mono">{activeUser.phone || '-'}</span>
                  </div>
                  <div className="order-summary-row">
                    <span style={{ color: 'var(--text-muted)' }}>Free / Total Cash</span>
                    <span className="mono" style={{ fontWeight: 700 }}>
                      {formatMoney(activeUser.availableCashBalance ?? activeUser.cashBalance)}
                    </span>
                  </div>
                  {(activeUser.reservedCash ?? 0) > 0 && (
                    <div className="order-summary-row">
                      <span style={{ color: 'var(--warn)' }}>Blocked Margin</span>
                      <span className="mono" style={{ color: 'var(--warn)' }}>
                        {formatMoney(activeUser.reservedCash)}
                      </span>
                    </div>
                  )}
                </div>

                <div style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => void openSecurityAuditModal()}
                  >
                    <History size={13} color="#00b386" /> Security Audit Log
                  </button>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={async () => {
                      setShowProfileMenu(false);
                      setShowAlertsOutbox(true);
                      setPushStatus(null);
                      try {
                        setOutboxItems(await api.getAlertNotifications(activeUser.id));
                      } catch {
                        setOutboxItems([]);
                      }
                    }}
                  >
                    <Bell size={13} color="#00b386" /> Offline Alerts &amp; Web Push
                  </button>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => {
                      setShowProfileMenu(false);
                      setAccountErr(null);
                      setAccountToast(null);
                      setCurPw('');
                      setNextPw('');
                      setShowPasswordModal(true);
                    }}
                  >
                    <Key size={13} /> Change Password
                  </button>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => {
                      setShowProfileMenu(false);
                      void api.exportPersonalData(activeUser.id);
                    }}
                  >
                    <Download size={13} color="#00b386" /> Export My Data (DPDP JSON)
                  </button>
                  {activeUser.role !== 'ADMIN' && (
                    <button
                      className="btn btn-sm"
                      style={{ width: '100%', justifyContent: 'flex-start' }}
                      onClick={() => {
                        setShowProfileMenu(false);
                        setAccountErr(null);
                        setAdminInviteInput('');
                        setShowAdminActivateModal(true);
                      }}
                    >
                      <ShieldAlert size={13} color="#d97706" /> Activate Admin Console
                    </button>
                  )}
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={async () => {
                      setShowProfileMenu(false);
                      try {
                        await api.logoutAllDevices(activeUser.id);
                      } catch {
                        // Ignore
                      }
                      onLogout();
                    }}
                  >
                    <LogOut size={13} /> Logout All Devices
                  </button>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => {
                      setShowProfileMenu(false);
                      onOpenNewDemat();
                    }}
                  >
                    <UserPlus size={13} /> Open Another Demat Account
                  </button>
                  <button
                    className="btn btn-sm btn-down"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => {
                      setShowProfileMenu(false);
                      setAccountErr(null);
                      setDeletePw('');
                      setShowDeleteModal(true);
                    }}
                  >
                    <Trash2 size={13} /> Delete Account
                  </button>
                  <button
                    className="btn btn-sm"
                    style={{ width: '100%', justifyContent: 'flex-start' }}
                    onClick={() => {
                      setShowProfileMenu(false);
                      onLogout();
                    }}
                  >
                    <LogOut size={13} /> Sign Out / Switch Account
                  </button>
                </div>
              </div>
            )}
          </div>

          <button
            className="btn btn-sm"
            onClick={onToggleTheme}
            title={theme === 'light' ? 'Switch to Dark Mode' : 'Switch to Light Mode'}
          >
            {theme === 'light' ? <Moon size={13} /> : <Sun size={13} />}
          </button>
        </div>
      </header>

      {/* Clean Groww Navigation Tabs + Clickable NIFTY / SENSEX / NIFTY BANK Strip */}
      <div className="sub-nav-bar">
        <nav className="nav-pills">
          <button
            className={`nav-pill ${activeView === 'explore' ? 'active' : ''}`}
            onClick={() => onChangeView('explore')}
          >
            <TrendingUp size={14} /> Stocks
          </button>
          <button
            className={`nav-pill ${activeView === 'screener' ? 'active' : ''}`}
            onClick={() => onChangeView('screener')}
          >
            <Compass size={14} /> Screener &amp; Market
          </button>
          <button
            className={`nav-pill ${activeView === 'mutualfunds' ? 'active' : ''}`}
            onClick={() => onChangeView('mutualfunds')}
          >
            <Layers size={14} /> Mutual Funds &amp; SIP {mfCount > 0 ? `(${mfCount})` : ''}
          </button>
          <button
            className={`nav-pill ${activeView === 'holdings' ? 'active' : ''}`}
            onClick={() => onChangeView('holdings')}
          >
            <Briefcase size={14} /> Holdings &amp; P&amp;L ({positionsCount + mfCount})
          </button>
          <button
            className={`nav-pill ${activeView === 'statements' ? 'active' : ''}`}
            onClick={() => onChangeView('statements')}
          >
            <FileSpreadsheet size={14} /> Orders &amp; Tax P&amp;L {pendingCount > 0 ? `(${pendingCount})` : ''}
          </button>
          {activeUser.role === 'ADMIN' && (
            <button
              className={`nav-pill ${activeView === 'admin' ? 'active' : ''}`}
              onClick={() => onChangeView('admin')}
            >
              <ShieldAlert size={14} /> Admin Console
            </button>
          )}
        </nav>

        <div className="indices-strip">
          {indices.map((idx) => {
            const up = idx.changePercent >= 0;
            const isSelected = activeView === 'explore' && selectedSymbol === idx.symbol;
            return (
              <button
                key={idx.symbol}
                type="button"
                onClick={() => {
                  onSelectIndex(idx.symbol);
                  onChangeView('explore');
                }}
                title={`Click to open ${idx.name} chart, technicals & news`}
                className="index-chip"
                style={{
                  cursor: 'pointer',
                  borderColor: isSelected ? 'var(--brand)' : 'var(--border-subtle)',
                  background: isSelected ? 'var(--brand-soft)' : 'var(--bg-elevated)',
                }}
              >
                <span style={{ fontWeight: 700, color: 'var(--text-primary)' }}>{idx.name}</span>
                <span className="mono" style={{ fontWeight: 600, color: 'var(--text-primary)' }}>
                  {formatNumber(idx.value)}
                </span>
                <span className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 600 }}>
                  {formatPercent(idx.changePercent)}
                </span>
              </button>
            );
          })}
          <span
            className={`status-pill ${sseConnected && exchangeOpen ? 'live' : 'paused'}`}
            title={sessionStatus?.detailMessage ?? 'NSE Session'}
          >
            <span className="pulse-dot" />
            {sessionStatus ? sessionStatus.statusBadge : feedMode === 'REAL_LIVE' ? 'NSE LIVE' : 'SIMULATED'}
          </span>
        </div>
      </div>

      {sessionStatus && !sessionStatus.exchangeOpen && feedMode === 'REAL_LIVE' && (
        <div
          style={{
            background: 'var(--warn-bg)',
            borderBottom: '1px solid rgba(217, 119, 6, 0.28)',
            color: 'var(--text-primary)',
            padding: '7px 22px',
            fontSize: 12,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
            flexWrap: 'wrap',
          }}
        >
          <span>
            <strong>
              {sessionStatus.statusBadge === 'NSE HOLIDAY' ? 'NSE Trading Holiday' : 'NSE Market Closed'}
            </strong>{' '}
            · {sessionStatus.detailMessage}. Place <strong>Advance (AMO)</strong> orders or test in After-Hours Paper mode.
          </span>
          <button className="btn btn-sm btn-primary" onClick={() => onToggleFeedMode('SIMULATED')}>
            <Zap size={12} /> Enable After-Hours Paper Mode
          </button>
        </div>
      )}

      {feedMode === 'SIMULATED' && (
        <div
          style={{
            background: 'var(--brand-soft)',
            borderBottom: '1px solid var(--up-border)',
            padding: '6px 22px',
            fontSize: 12,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
          }}
        >
          <span>
            <strong>After-Hours Paper Mode Active</strong> — Simulated ticks enabled for 24×7 order testing.
          </span>
          <button className="btn btn-sm" onClick={() => onToggleFeedMode('REAL_LIVE')}>
            Return to Live NSE Feed
          </button>
        </div>
      )}

      {showDepositModal && (
        <div className="modal-backdrop" onClick={() => setShowDepositModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title">
                <Wallet size={15} /> Demat Wallet Funds ({formatMoney(activeUser.cashBalance)})
              </div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowDepositModal(false)}>
                Close
              </button>
            </div>
            <form className="panel-body" onSubmit={handleDepositSubmit}>
              <div className="segmented" style={{ marginBottom: 12 }}>
                <button
                  type="button"
                  className={`seg-btn ${walletTab === 'deposit' ? 'buy-active' : ''}`}
                  onClick={() => {
                    setWalletTab('deposit');
                    setModalError(null);
                  }}
                >
                  + Add Money
                </button>
                <button
                  type="button"
                  className={`seg-btn ${walletTab === 'withdraw' ? 'sell-active' : ''}`}
                  onClick={() => {
                    setWalletTab('withdraw');
                    setModalError(null);
                    setDepositAmt('10000');
                  }}
                >
                  Withdraw (2FA OTP)
                </button>
              </div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Amount (₹)</div>
                  <input
                    className="input mono"
                    type="number"
                    min="1"
                    step="100"
                    required
                    value={depositAmt}
                    onChange={(e) => setDepositAmt(e.target.value)}
                  />
                </label>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  {[10000, 50000, 100000, 500000].map((preset) => (
                    <button
                      key={preset}
                      type="button"
                      className="btn btn-sm"
                      onClick={() => setDepositAmt(String(preset))}
                    >
                      {walletTab === 'deposit' ? '+' : ''}{formatMoney(preset)}
                    </button>
                  ))}
                </div>
                {walletTab === 'withdraw' && (
                  <div style={{ padding: 10, borderRadius: 8, background: 'var(--bg-elevated)', display: 'flex', flexDirection: 'column', gap: 8 }}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                      <span style={{ fontSize: 11.5, color: 'var(--text-secondary)' }}>
                        SMS OTP Confirmation Required
                      </span>
                      <button type="button" className="btn btn-sm btn-primary" disabled={busy} onClick={() => void handleRequestWithdrawOtp()}>
                        Send Withdrawal OTP
                      </button>
                    </div>
                    {wdHint && <div className="up-text" style={{ fontSize: 11 }}>{wdHint}</div>}
                    {wdChallengeId && (
                      <input
                        className="input mono"
                        maxLength={6}
                        required
                        placeholder="Enter 6-digit OTP"
                        value={wdOtpCode}
                        onChange={(e) => setWdOtpCode(e.target.value.replace(/\D/g, ''))}
                      />
                    )}
                  </div>
                )}
                {modalError && <div className="alert-error">{modalError}</div>}
                <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 6 }}>
                  <button type="button" className="btn" onClick={() => setShowDepositModal(false)}>
                    Cancel
                  </button>
                  <button type="submit" className={`btn ${walletTab === 'deposit' ? 'btn-up' : 'btn-down'}`} disabled={busy}>
                    {busy ? 'Processing...' : walletTab === 'deposit' ? 'Add Money' : 'Confirm Withdrawal'}
                  </button>
                </div>
              </div>
            </form>
          </div>
        </div>
      )}

      {showAuditModal && (
        <div className="modal-backdrop" onClick={() => setShowAuditModal(false)}>
          <div className="modal-card modal-wide" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title">
                <ShieldCheck size={15} color="#00b386" /> Security Audit Log — @{activeUser.username}
              </div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowAuditModal(false)}>
                Close
              </button>
            </div>
            <div className="panel-body">
              <div className="table-wrap" style={{ maxHeight: 340, overflowY: 'auto' }}>
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>Time</th>
                      <th>Event</th>
                      <th>Details</th>
                    </tr>
                  </thead>
                  <tbody>
                    {auditLogs.map((log) => (
                      <tr key={log.id}>
                        <td className="mono" style={{ fontSize: 11 }}>{formatDateTime(log.createdAt)}</td>
                        <td><span className="badge badge-neutral mono">{log.eventType}</span></td>
                        <td style={{ whiteSpace: 'normal', fontSize: 12 }}>{log.details}</td>
                      </tr>
                    ))}
                    {auditLogs.length === 0 && (
                      <tr>
                        <td colSpan={3} style={{ textAlign: 'center', padding: 18, color: 'var(--text-muted)' }}>
                          No audit events recorded yet.
                        </td>
                      </tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
        </div>
      )}

      {showAiModal && (
        <div className="modal-backdrop" onClick={() => setShowAiModal(false)}>
          <div className="modal-card modal-wide" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title">
                <Sparkles size={15} color="#00b386" /> Gemini AI Market &amp; Wealth Copilot
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <span className="badge badge-up">{aiAnswer?.modelUsed || aiModelName || 'Gemini 3 Flash'}</span>
                <button className="btn btn-sm btn-ghost" onClick={() => setShowAiModal(false)}>
                  Close
                </button>
              </div>
            </div>
            <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div style={{ fontSize: 12, color: 'var(--text-secondary)', display: 'flex', gap: 10, flexWrap: 'wrap' }}>
                <span>
                  Active Stock: <strong>{selectedStock ? `${cleanTicker(selectedStock.symbol)} (${formatMoney(selectedStock.currentPrice, selectedStock.currency)})` : 'None'}</strong>
                </span>
                <span>· Equity Positions: <strong>{portfolio?.positions.length ?? 0}</strong></span>
                <span>· MF Schemes: <strong>{mfHoldings.length}</strong></span>
                <span>· Cash: <strong>{formatMoney(activeUser.cashBalance)}</strong></span>
              </div>

              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                {[
                  {
                    label: selectedStock ? `Analyze ${cleanTicker(selectedStock.symbol)}` : 'Analyze Stock',
                    q: selectedStock
                      ? `Analyze ${selectedStock.companyName} (${selectedStock.symbol}) earnings, technicals, support/resistance and key risks.`
                      : 'Which large-cap NSE stocks look strongest technically?',
                  },
                  {
                    label: 'Audit My Portfolio',
                    q: 'Review my current stock holdings, mutual funds, sector diversification, and cash allocation.',
                  },
                  {
                    label: 'SIP & Mutual Fund Plan',
                    q: 'Suggest a balanced Monthly SIP strategy across Flexi Cap, Nifty 50 Index, and Mid/Small Cap mutual funds.',
                  },
                  {
                    label: 'NIFTY & SENSEX Outlook',
                    q: 'Give a concise macro and technical outlook on Indian NIFTY 50 and BSE SENSEX.',
                  },
                ].map((preset) => (
                  <button
                    key={preset.label}
                    type="button"
                    className="btn btn-sm"
                    disabled={aiBusy}
                    onClick={() => {
                      setAiQuestion(preset.q);
                      void runCopilotQuery(preset.q);
                    }}
                  >
                    <Sparkles size={11} color="#00b386" /> {preset.label}
                  </button>
                ))}
              </div>

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  if (aiQuestion.trim()) void runCopilotQuery(aiQuestion.trim());
                }}
                style={{ display: 'flex', gap: 8 }}
              >
                <input
                  className="input"
                  placeholder="Ask Gemini AI about results, support/resistance, P&L, tax, or SIPs..."
                  value={aiQuestion}
                  onChange={(e) => setAiQuestion(e.target.value)}
                />
                <button type="submit" className="btn btn-primary" disabled={aiBusy}>
                  {aiBusy ? 'Thinking...' : 'Ask AI'}
                </button>
              </form>

              {aiBusy && !aiAnswer && (
                <div style={{ padding: 20, textAlign: 'center', color: 'var(--text-muted)' }}>
                  Running live Gemini AI research across market &amp; portfolio data...
                </div>
              )}

              {aiAnswer && (
                <div
                  style={{
                    padding: 14,
                    borderRadius: 10,
                    background: 'var(--brand-soft)',
                    border: '1px solid var(--up-border)',
                  }}
                >
                  <div style={{ fontWeight: 700, fontSize: 14, marginBottom: 6 }}>{aiAnswer.headline}</div>
                  <div style={{ fontSize: 13, lineHeight: 1.55, marginBottom: 10 }}>{aiAnswer.answer}</div>
                  <ul style={{ margin: 0, paddingLeft: 18, fontSize: 12.5, lineHeight: 1.55, color: 'var(--text-secondary)' }}>
                    {aiAnswer.keyBullets.map((b, i) => (
                      <li key={i}>{b}</li>
                    ))}
                  </ul>
                  <div style={{ fontSize: 10.5, color: 'var(--text-muted)', marginTop: 8 }}>
                    Educational AI summary only (per-user rate limited) — not SEBI-registered investment advice.
                  </div>
                </div>
              )}
            </div>
          </div>
        </div>
      )}
      {showPasswordModal && (
        <div className="modal-backdrop" onClick={() => setShowPasswordModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title"><Key size={15} color="#00b386" /> Change Account Password</div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowPasswordModal(false)}>Close</button>
            </div>
            <form
              className="panel-body"
              style={{ display: 'flex', flexDirection: 'column', gap: 10 }}
              onSubmit={async (e) => {
                e.preventDefault();
                setAccountErr(null);
                setAccountToast(null);
                setBusy(true);
                try {
                  await api.changePassword(activeUser.id, curPw, nextPw);
                  setAccountToast('Password updated (PBKDF2-600k) and session rotated.');
                  setCurPw('');
                  setNextPw('');
                  if (onAccountUpdated) await onAccountUpdated();
                } catch (err) {
                  setAccountErr(err instanceof Error ? err.message : 'Password change failed');
                } finally {
                  setBusy(false);
                }
              }}
            >
              <input className="input" type="password" required placeholder="Current password" value={curPw} onChange={(e) => setCurPw(e.target.value)} />
              <input className="input" type="password" required minLength={8} placeholder="New password (8+ strong chars)" value={nextPw} onChange={(e) => setNextPw(e.target.value)} />
              {accountErr && <div className="alert-error">{accountErr}</div>}
              {accountToast && <div className="alert-success">{accountToast}</div>}
              <button type="submit" className="btn btn-primary" disabled={busy}>Update Password</button>
            </form>
          </div>
        </div>
      )}

      {showAlertsOutbox && (
        <div className="modal-backdrop" onClick={() => setShowAlertsOutbox(false)}>
          <div className="modal-card modal-wide" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title"><Bell size={15} color="#00b386" /> Offline Email &amp; Web Push Alert Outbox</div>
              <div style={{ display: 'flex', gap: 8 }}>
                <button
                  className="btn btn-sm btn-primary"
                  onClick={async () => {
                    try {
                      const host = window.location.host;
                      if ('Notification' in window) {
                        const perm = await Notification.requestPermission();
                        await api.subscribePush(activeUser.id, `webpush://${host}/u/${activeUser.id}/${perm}`);
                        setPushStatus(`Browser Push Permission: ${perm}`);
                      } else {
                        await api.subscribePush(activeUser.id, `webpush://${host}/u/${activeUser.id}`);
                        setPushStatus('Registered PWA Web Push endpoint cleanly.');
                      }
                    } catch {
                      setPushStatus('Unable to register push subscription.');
                    }
                  }}
                >
                  Enable Browser Push
                </button>
                <button className="btn btn-sm btn-ghost" onClick={() => setShowAlertsOutbox(false)}>Close</button>
              </div>
            </div>
            <div className="panel-body">
              {pushStatus && <div className="alert-success" style={{ marginBottom: 10 }}>{pushStatus}</div>}
              <div className="table-wrap" style={{ maxHeight: 300, overflowY: 'auto' }}>
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>Channel</th>
                      <th>Recipient</th>
                      <th>Subject</th>
                      <th>Message</th>
                      <th>Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    {outboxItems.map((n) => (
                      <tr key={n.id}>
                        <td><span className="badge badge-neutral mono">{n.channel}</span></td>
                        <td className="mono" style={{ fontSize: 11 }}>{n.recipient}</td>
                        <td style={{ fontWeight: 600, fontSize: 12 }}>{n.subject}</td>
                        <td style={{ whiteSpace: 'normal', fontSize: 11.5 }}>{n.message}</td>
                        <td><span className="badge badge-up mono">{n.status}</span></td>
                      </tr>
                    ))}
                    {outboxItems.length === 0 && (
                      <tr><td colSpan={5} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 14 }}>No offline alerts dispatched yet.</td></tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
        </div>
      )}

      {showAdminActivateModal && (
        <div className="modal-backdrop" onClick={() => setShowAdminActivateModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title"><ShieldAlert size={15} color="#d97706" /> Activate Admin Console Role</div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowAdminActivateModal(false)}>Close</button>
            </div>
            <form
              className="panel-body"
              style={{ display: 'flex', flexDirection: 'column', gap: 10 }}
              onSubmit={async (e) => {
                e.preventDefault();
                setAccountErr(null);
                setBusy(true);
                try {
                  await api.activateAdmin(activeUser.id, adminInviteInput);
                  if (onAccountUpdated) await onAccountUpdated();
                  setShowAdminActivateModal(false);
                  onChangeView('admin');
                } catch (err) {
                  setAccountErr(err instanceof Error ? err.message : 'Admin invite verification failed');
                } finally {
                  setBusy(false);
                }
              }}
            >
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Enter the server Admin Invite Code displayed in your ApexGroww launch console.
              </div>
              <input className="input mono" required placeholder="ADM-..." value={adminInviteInput} onChange={(e) => setAdminInviteInput(e.target.value)} />
              {accountErr && <div className="alert-error">{accountErr}</div>}
              <button type="submit" className="btn btn-primary" disabled={busy}>Unlock Admin Console</button>
            </form>
          </div>
        </div>
      )}

      {showDeleteModal && (
        <div className="modal-backdrop" onClick={() => setShowDeleteModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title down-text"><Trash2 size={15} /> Permanently Delete Demat Account</div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowDeleteModal(false)}>Close</button>
            </div>
            <form
              className="panel-body"
              style={{ display: 'flex', flexDirection: 'column', gap: 10 }}
              onSubmit={async (e) => {
                e.preventDefault();
                setAccountErr(null);
                setBusy(true);
                try {
                  await api.deleteAccount(activeUser.id, deletePw);
                  setShowDeleteModal(false);
                  if (onAccountDeleted) onAccountDeleted();
                  else onLogout();
                } catch (err) {
                  setAccountErr(err instanceof Error ? err.message : 'Deletion failed');
                } finally {
                  setBusy(false);
                }
              }}
            >
              <div style={{ fontSize: 12, color: 'var(--text-secondary)' }}>
                Under the DPDP Act right to erasure, deleting <strong>@{activeUser.username}</strong> permanently removes all KYC fields, holdings, orders, alerts, and logs.
              </div>
              <input className="input" type="password" required placeholder="Confirm with account password" value={deletePw} onChange={(e) => setDeletePw(e.target.value)} />
              {accountErr && <div className="alert-error">{accountErr}</div>}
              <button type="submit" className="btn btn-down" disabled={busy}>Permanently Delete My Account</button>
            </form>
          </div>
        </div>
      )}
    </>
  );
}

import { CheckCircle2, KeyRound, ShieldCheck, Smartphone, TrendingUp, UserPlus } from 'lucide-react';
import { useState } from 'react';
import { api } from '../api';
import type { MarketIndexQuote, UserAccountSnapshot } from '../types';
import { formatMoney, formatNumber, formatPercent } from '../utils/format';

interface DematOnboardingProps {
  existingUsers: UserAccountSnapshot[];
  indices: MarketIndexQuote[];
  onCancel?: () => void;
  onCreateDemat: (payload: {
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
  }) => Promise<void>;
  onLoginDemat: (username: string, password: string) => Promise<void>;
}

export function DematOnboarding({
  existingUsers,
  indices,
  onCancel,
  onCreateDemat,
  onLoginDemat,
}: DematOnboardingProps) {
  const [mode, setMode] = useState<'register' | 'login' | 'forgot'>(existingUsers.length > 0 ? 'login' : 'register');
  const [displayName, setDisplayName] = useState('');
  const [username, setUsername] = useState('');
  const [panNumber, setPanNumber] = useState('');
  const [phone, setPhone] = useState('');
  const [email, setEmail] = useState('');
  const [consentGiven, setConsentGiven] = useState(true);
  const [password, setPassword] = useState('');
  const [initialCash, setInitialCash] = useState('100000');

  const [otpChallengeId, setOtpChallengeId] = useState('');
  const [otpCode, setOtpCode] = useState('');
  const [otpHint, setOtpHint] = useState<string | null>(null);
  const [otpBusy, setOtpBusy] = useState(false);

  const [loginUsername, setLoginUsername] = useState(existingUsers[0]?.username ?? '');
  const [loginPassword, setLoginPassword] = useState('');

  const [forgotUsername, setForgotUsername] = useState(existingUsers[0]?.username ?? '');
  const [forgotNewPassword, setForgotNewPassword] = useState('');
  const [forgotSuccess, setForgotSuccess] = useState<string | null>(null);

  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function handleSendOtp() {
    setError(null);
    setOtpBusy(true);
    try {
      const res = await api.requestOtp(phone, 'REGISTER');
      setOtpChallengeId(res.challengeId);
      setOtpHint(`SMS OTP sent to ${res.maskedTarget} (Sandbox preview code: ${res.sandboxHint})`);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to send OTP');
    } finally {
      setOtpBusy(false);
    }
  }

  async function handleSendForgotOtp() {
    setError(null);
    setForgotSuccess(null);
    setOtpBusy(true);
    try {
      const res = await api.requestOtp('', 'FORGOT_PASSWORD', undefined, forgotUsername);
      setOtpChallengeId(res.challengeId);
      setOtpHint(`Recovery OTP sent to ${res.maskedTarget} (Sandbox preview code: ${res.sandboxHint})`);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to send recovery OTP');
    } finally {
      setOtpBusy(false);
    }
  }

  async function handleRegister(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await onCreateDemat({
        username,
        displayName,
        panNumber: panNumber.trim() ? panNumber.toUpperCase() : '',
        phone: phone.trim(),
        email: email.trim(),
        consentGiven,
        password,
        initialCash: Number(initialCash),
        otpChallengeId: otpChallengeId || undefined,
        otpCode: otpCode || undefined,
      });
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to open Demat account');
    } finally {
      setBusy(false);
    }
  }

  async function handleLogin(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await onLoginDemat(loginUsername, loginPassword);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Invalid Demat credentials');
    } finally {
      setBusy(false);
    }
  }

  async function handleForgotSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setForgotSuccess(null);
    setBusy(true);
    try {
      await api.forgotPassword({
        username: forgotUsername,
        otpChallengeId,
        otpCode,
        newPassword: forgotNewPassword,
      });
      setForgotSuccess('Password reset complete! You can now sign in with your new password.');
      setLoginUsername(forgotUsername);
      setOtpChallengeId('');
      setOtpCode('');
      setOtpHint(null);
      setMode('login');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Password recovery failed');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div
      style={{
        minHeight: '100vh',
        background: 'var(--bg-root)',
        display: 'flex',
        flexDirection: 'column',
      }}
    >
      <header className="groww-header">
        <div className="brand-group">
          <div className="brand-logo">AG</div>
          <div>
            <div className="brand-title">ApexGroww</div>
            <div className="brand-sub">Stocks, Demat &amp; Wealth Platform</div>
          </div>
        </div>

        <div className="indices-strip">
          {indices.slice(0, 2).map((idx) => {
            const up = idx.changePercent >= 0;
            return (
              <div key={idx.symbol} className="index-chip">
                <span style={{ fontWeight: 700 }}>{idx.name}</span>
                <span className="mono">{formatNumber(idx.value)}</span>
                <span className={`mono ${up ? 'up-text' : 'down-text'}`} style={{ fontWeight: 600 }}>
                  {formatPercent(idx.changePercent)}
                </span>
              </div>
            );
          })}
        </div>
      </header>

      <div
        style={{
          flex: 1,
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(340px, 1fr))',
          gap: 32,
          maxWidth: 1080,
          width: '100%',
          margin: '0 auto',
          padding: '36px 24px',
          alignItems: 'center',
        }}
      >
        <div>
          <span className="badge badge-up" style={{ marginBottom: 14, fontSize: 12, padding: '4px 10px' }}>
            <ShieldCheck size={14} /> OWASP PBKDF2 (600k) · DPDP Compliant Paper Demat
          </span>
          <h1 style={{ fontSize: 33, lineHeight: 1.18, margin: '0 0 14px', fontWeight: 800 }}>
            Invest in NSE &amp; BSE Stocks with Real-World Controls
          </h1>
          <p style={{ fontSize: 14.5, color: 'var(--text-secondary)', lineHeight: 1.6, margin: '0 0 22px' }}>
            Open a paper Demat account with data minimization (PAN &amp; phone optional), AES-256-GCM encryption,
            strict reserved margin blocking, live Bid/Ask execution, FIFO Stock &amp; Mutual Fund Tax P&amp;L, and PDF Contract Notes.
          </p>

          <div style={{ display: 'flex', flexDirection: 'column', gap: 11 }}>
            {[
              'Real-time NSE / BSE quotes, NIFTY 50 & SENSEX + Holiday Calendar',
              'Statutory Indian Brokerage/STT/GST/DP charges + Contract Note PDFs',
              'Pending Limit/GTT/AMO reserve cash & shares with DAY close expiry',
              'Export Personal Data (DPDP JSON) & Delete Account anytime',
            ].map((point) => (
              <div key={point} style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 13 }}>
                <CheckCircle2 size={16} color="#00b386" />
                <span>{point}</span>
              </div>
            ))}
          </div>
        </div>

        <section className="panel" style={{ padding: 0 }}>
          <div className="panel-header" style={{ justifyContent: 'space-between', flexWrap: 'wrap', gap: 6 }}>
            <div className="panel-title">
              <TrendingUp size={16} color="#00b386" />
              {mode === 'register' ? 'Open Demat Account' : mode === 'forgot' ? 'Reset Password (OTP)' : 'Sign In to Demat'}
            </div>
            <div className="control-group">
              {existingUsers.length > 0 && (
                <button
                  type="button"
                  className={`btn btn-sm btn-ghost ${mode === 'login' ? 'active' : ''}`}
                  onClick={() => {
                    setMode('login');
                    setError(null);
                  }}
                >
                  <KeyRound size={12} /> Sign In
                </button>
              )}
              <button
                type="button"
                className={`btn btn-sm btn-ghost ${mode === 'register' ? 'active' : ''}`}
                onClick={() => {
                  setMode('register');
                  setError(null);
                }}
              >
                <UserPlus size={12} /> New Demat
              </button>
              {existingUsers.length > 0 && (
                <button
                  type="button"
                  className={`btn btn-sm btn-ghost ${mode === 'forgot' ? 'active' : ''}`}
                  onClick={() => {
                    setMode('forgot');
                    setError(null);
                  }}
                >
                  Forgot?
                </button>
              )}
            </div>
          </div>

          {mode === 'register' && (
            <form className="panel-body" onSubmit={handleRegister} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Full Name</div>
                  <input
                    className="input"
                    required
                    placeholder="e.g. Daman Singh"
                    value={displayName}
                    onChange={(e) => setDisplayName(e.target.value)}
                  />
                </label>

                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Username / Login ID</div>
                  <input
                    className="input"
                    required
                    placeholder="e.g. daman_s"
                    value={username}
                    onChange={(e) => setUsername(e.target.value)}
                  />
                </label>
              </div>

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>PAN (Optional · AES Encrypted)</div>
                  <input
                    className="input mono"
                    maxLength={10}
                    placeholder="Optional (ABCDE1234F)"
                    value={panNumber}
                    onChange={(e) => setPanNumber(e.target.value.toUpperCase())}
                  />
                </label>

                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Email (Optional Offline Alerts)</div>
                  <input
                    className="input"
                    type="email"
                    placeholder="you@example.com"
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                  />
                </label>
              </div>

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Mobile (Optional · 10 digits)</div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <input
                      className="input mono"
                      maxLength={10}
                      placeholder="Optional mobile"
                      value={phone}
                      onChange={(e) => setPhone(e.target.value.replace(/\D/g, ''))}
                    />
                    <button
                      type="button"
                      className="btn btn-sm"
                      disabled={otpBusy || phone.length !== 10}
                      onClick={() => void handleSendOtp()}
                      title="Verify mobile via 6-digit SMS OTP"
                    >
                      <Smartphone size={12} /> {otpBusy ? '...' : 'OTP'}
                    </button>
                  </div>
                </label>

                <label>
                  <div className="stat-cell-label" style={{ marginBottom: 4 }}>Password (8+ chars, A-z &amp; 0-9)</div>
                  <input
                    className="input"
                    type="password"
                    required
                    minLength={8}
                    placeholder="Min 8 strong chars"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                  />
                </label>
              </div>

              {otpHint && (
                <div
                  style={{
                    padding: '8px 10px',
                    borderRadius: 8,
                    background: 'var(--brand-soft)',
                    border: '1px solid var(--up-border)',
                    fontSize: 11.5,
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 8,
                    flexWrap: 'wrap',
                  }}
                >
                  <span>{otpHint}</span>
                  <input
                    className="input mono"
                    style={{ width: 115, padding: '5px 8px' }}
                    maxLength={6}
                    placeholder="Enter OTP"
                    value={otpCode}
                    onChange={(e) => setOtpCode(e.target.value.replace(/\D/g, ''))}
                  />
                </div>
              )}

              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>Initial Virtual Wallet (₹)</div>
                <input
                  className="input mono"
                  type="number"
                  min={100}
                  step={100}
                  required
                  value={initialCash}
                  onChange={(e) => setInitialCash(e.target.value)}
                />
                <div style={{ display: 'flex', gap: 6, marginTop: 6, flexWrap: 'wrap' }}>
                  {[50000, 100000, 500000, 1000000].map((amt) => (
                    <button key={amt} type="button" className="btn btn-sm" onClick={() => setInitialCash(String(amt))}>
                      {formatMoney(amt)}
                    </button>
                  ))}
                </div>
              </label>

              <label style={{ display: 'flex', alignItems: 'flex-start', gap: 8, fontSize: 11.5, color: 'var(--text-secondary)', cursor: 'pointer' }}>
                <input
                  type="checkbox"
                  checked={consentGiven}
                  onChange={(e) => setConsentGiven(e.target.checked)}
                  style={{ marginTop: 2 }}
                />
                <span>
                  I consent to storing my paper-trading profile under the DPDP Act, 2023 (exportable &amp; deletable anytime).
                </span>
              </label>

              {error && <div className="alert-error">{error}</div>}

              <div style={{ display: 'flex', gap: 10, marginTop: 4 }}>
                {onCancel && (
                  <button type="button" className="btn" onClick={onCancel}>
                    Back
                  </button>
                )}
                <button type="submit" className="btn btn-primary" style={{ flex: 1, padding: '11px 14px' }} disabled={busy}>
                  <UserPlus size={15} />
                  {busy ? 'Creating Account...' : 'Open Paper Demat Account'}
                </button>
              </div>
            </form>
          )}

          {mode === 'login' && (
            <form className="panel-body" onSubmit={handleLogin} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              {forgotSuccess && <div className="alert-success">{forgotSuccess}</div>}
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>Select Demat Account</div>
                <select
                  aria-label="Choose Demat Account"
                  className="select"
                  value={loginUsername}
                  onChange={(e) => setLoginUsername(e.target.value)}
                >
                  {existingUsers.map((u) => (
                    <option key={u.id} value={u.username}>
                      {u.displayName} (@{u.username}) — BO ID: {u.dematId || u.id}
                    </option>
                  ))}
                </select>
              </label>

              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>Account Password</div>
                <input
                  className="input"
                  type="password"
                  required
                  minLength={6}
                  placeholder="Enter account password"
                  value={loginPassword}
                  onChange={(e) => setLoginPassword(e.target.value)}
                />
              </label>

              {error && <div className="alert-error">{error}</div>}

              <button type="submit" className="btn btn-primary" style={{ padding: '11px 14px' }} disabled={busy}>
                <KeyRound size={15} />
                {busy ? 'Authenticating Session...' : 'Unlock Demat Account'}
              </button>
            </form>
          )}

          {mode === 'forgot' && (
            <form className="panel-body" onSubmit={handleForgotSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>Account Username</div>
                <div style={{ display: 'flex', gap: 6 }}>
                  <input
                    className="input"
                    required
                    value={forgotUsername}
                    onChange={(e) => setForgotUsername(e.target.value)}
                    placeholder="e.g. arjun_sharma"
                  />
                  <button
                    type="button"
                    className="btn btn-sm btn-primary"
                    disabled={otpBusy || !forgotUsername.trim()}
                    onClick={() => void handleSendForgotOtp()}
                  >
                    Send OTP
                  </button>
                </div>
              </label>
              {otpHint && <div className="up-text" style={{ fontSize: 11.5 }}>{otpHint}</div>}
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>6-Digit Recovery OTP</div>
                <input
                  className="input mono"
                  maxLength={6}
                  required
                  value={otpCode}
                  onChange={(e) => setOtpCode(e.target.value.replace(/\D/g, ''))}
                  placeholder="Enter OTP"
                />
              </label>
              <label>
                <div className="stat-cell-label" style={{ marginBottom: 4 }}>New Password (8+ chars, A-z &amp; 0-9)</div>
                <input
                  className="input"
                  type="password"
                  minLength={8}
                  required
                  value={forgotNewPassword}
                  onChange={(e) => setForgotNewPassword(e.target.value)}
                />
              </label>
              {error && <div className="alert-error">{error}</div>}
              <button type="submit" className="btn btn-primary" disabled={busy || !otpChallengeId}>
                {busy ? 'Resetting...' : 'Reset Password via OTP'}
              </button>
            </form>
          )}
        </section>
      </div>
    </div>
  );
}

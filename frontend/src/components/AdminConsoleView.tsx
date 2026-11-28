import { Calendar, CheckCircle2, Play, ShieldAlert, Unlock, Upload } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import type { AdminOverview, MarketRulesConfig } from '../types';
import { formatDateTime } from '../utils/format';

interface AdminConsoleViewProps {
  onRefreshAccount: () => Promise<void>;
}

export function AdminConsoleView({ onRefreshAccount }: AdminConsoleViewProps) {
  const [data, setData] = useState<AdminOverview | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const [caSymbol, setCaSymbol] = useState('TCS.NS');
  const [caType, setCaType] = useState<'DIVIDEND' | 'SPLIT' | 'BONUS'>('DIVIDEND');
  const [caRatio, setCaRatio] = useState('15.00');
  const [caExDate, setCaExDate] = useState(() => new Date().toISOString().slice(0, 10));
  const [caDesc, setCaDesc] = useState('Special Interim Dividend');
  const [caCsv, setCaCsv] = useState('INFY.NS,DIVIDEND,12.50,2026-12-01,Special Dividend\nWIPRO.NS,BONUS,1,2026-12-10,1:1 Bonus Issue');

  const [holDate, setHolDate] = useState('2026-12-31');
  const [holDesc, setHolDesc] = useState('Year-End Settlement Holiday');

  const [rulesEdit, setRulesEdit] = useState<Partial<MarketRulesConfig>>({});

  const load = useCallback(async () => {
    setErr(null);
    try {
      const ov = await api.getAdminOverview();
      setData(ov);
      if (ov.rulesHistory.length > 0) {
        setRulesEdit(ov.rulesHistory[0]);
      }
    } catch (e) {
      setErr(e instanceof Error ? e.message : 'Unable to load Admin console');
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function runAction(fn: () => Promise<void>) {
    setBusy(true);
    setMsg(null);
    setErr(null);
    try {
      await fn();
      await load();
      await onRefreshAccount();
    } catch (e) {
      setErr(e instanceof Error ? e.message : 'Admin action failed');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <section className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <ShieldAlert size={16} color="#00b386" /> Administrator Console &amp; Exchange Controls
          </div>
          <button
            className="btn btn-sm btn-primary"
            disabled={busy}
            onClick={() =>
              void runAction(async () => {
                const res = await api.adminRunSchedulers();
                setMsg(
                  `Schedulers executed: ${res.sipsExecuted} SIPs, ${res.corporateActionsApplied} Corp Actions, ${res.dayOrdersExpired} DAY Expiries, ${res.misSquaredOff} MIS Square-Offs.`
                );
              })
            }
          >
            <Play size={12} /> Run Daily Schedulers Now
          </button>
        </div>
        <div className="panel-body">
          {msg && <div className="alert-success" style={{ marginBottom: 10 }}>{msg}</div>}
          {err && <div className="alert-error" style={{ marginBottom: 10 }}>{err}</div>}

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 12 }}>
            <div className="stat-cell">
              <div className="stat-cell-label">Registered Accounts</div>
              <div className="stat-cell-value mono">{data?.users.length ?? 0}</div>
            </div>
            <div className="stat-cell">
              <div className="stat-cell-label">Exchange Holidays Configured</div>
              <div className="stat-cell-value mono">{data?.holidays.length ?? 0}</div>
            </div>
            <div className="stat-cell">
              <div className="stat-cell-label">Corporate Actions Calendar</div>
              <div className="stat-cell-value mono">{data?.corporateActions.length ?? 0}</div>
            </div>
            <div className="stat-cell">
              <div className="stat-cell-label">Offline Email/Push Outbox</div>
              <div className="stat-cell-value mono">{data?.offlineNotifications.length ?? 0}</div>
            </div>
          </div>
        </div>
      </section>

      <div className="dashboard-two-col">
        {/* User Lockout Unlock & Roles */}
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">User Lockout Recovery &amp; Roles</div>
          </div>
          <div className="table-wrap" style={{ maxHeight: 280, overflowY: 'auto' }}>
            <table className="data-table">
              <thead>
                <tr>
                  <th>User</th>
                  <th>Role / KYC</th>
                  <th>Reset Req</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                {(data?.users ?? []).map((u) => (
                  <tr key={u.id}>
                    <td>
                      <strong>{u.displayName}</strong>
                      <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>@{u.username}</div>
                    </td>
                    <td>
                      <span className={`badge ${u.role === 'ADMIN' ? 'badge-up' : 'badge-neutral'}`}>{u.role || 'USER'}</span>
                      <div className="mono" style={{ fontSize: 10.5 }}>{u.panNumber || 'No PAN (DPDP)'}</div>
                    </td>
                    <td>{u.mustChangePassword ? <span className="badge badge-warn">Reset Due</span> : 'OK'}</td>
                    <td>
                      <button
                        className="btn btn-sm"
                        disabled={busy}
                        onClick={() =>
                          void runAction(async () => {
                            await api.adminUnlockUser(u.id);
                            setMsg(`Cleared failed login lockout for @${u.username}`);
                          })
                        }
                      >
                        <Unlock size={12} /> Unlock
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>

        {/* Effective Statutory Charges, Tax & Circuit Config */}
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Effective Charges, Tax Rates &amp; Circuit Config</div>
          </div>
          <div className="panel-body" style={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', gap: 8 }}>
            <label>
              <div className="stat-cell-label">Effective Date</div>
              <input
                className="input mono"
                value={rulesEdit.effectiveFrom ?? '2026-04-01'}
                onChange={(e) => setRulesEdit((p) => ({ ...p, effectiveFrom: e.target.value }))}
              />
            </label>
            <label>
              <div className="stat-cell-label">STCG Rate (0.20)</div>
              <input
                className="input mono"
                type="number"
                step="0.01"
                value={rulesEdit.stcgTaxRate ?? 0.2}
                onChange={(e) => setRulesEdit((p) => ({ ...p, stcgTaxRate: Number(e.target.value) }))}
              />
            </label>
            <label>
              <div className="stat-cell-label">LTCG Rate (0.125)</div>
              <input
                className="input mono"
                type="number"
                step="0.005"
                value={rulesEdit.ltcgTaxRate ?? 0.125}
                onChange={(e) => setRulesEdit((p) => ({ ...p, ltcgTaxRate: Number(e.target.value) }))}
              />
            </label>
            <label>
              <div className="stat-cell-label">LTCG Exemption (₹)</div>
              <input
                className="input mono"
                type="number"
                value={rulesEdit.ltcgExemption ?? 125000}
                onChange={(e) => setRulesEdit((p) => ({ ...p, ltcgExemption: Number(e.target.value) }))}
              />
            </label>
            <label>
              <div className="stat-cell-label">Circuit Limit (0.20)</div>
              <input
                className="input mono"
                type="number"
                step="0.05"
                value={rulesEdit.circuitLimitPct ?? 0.2}
                onChange={(e) => setRulesEdit((p) => ({ ...p, circuitLimitPct: Number(e.target.value) }))}
              />
            </label>
            <label>
              <div className="stat-cell-label">Tick Size (₹)</div>
              <input
                className="input mono"
                type="number"
                step="0.05"
                value={rulesEdit.tickSize ?? 0.05}
                onChange={(e) => setRulesEdit((p) => ({ ...p, tickSize: Number(e.target.value) }))}
              />
            </label>
            <div style={{ gridColumn: '1 / -1', marginTop: 4 }}>
              <button
                className="btn btn-sm btn-primary"
                disabled={busy}
                onClick={() =>
                  void runAction(async () => {
                    await api.adminSaveRules(rulesEdit);
                    setMsg('Saved new effective-dated rules configuration revision.');
                  })
                }
              >
                <CheckCircle2 size={12} /> Save New Effective Rule Revision
              </button>
            </div>
          </div>
        </section>
      </div>

      <div className="dashboard-two-col">
        {/* Corporate Actions Admin Entry & CSV Import */}
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Corporate Actions Entry &amp; CSV Import</div>
          </div>
          <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr 1fr', gap: 6 }}>
              <input className="input mono" value={caSymbol} onChange={(e) => setCaSymbol(e.target.value)} placeholder="TCS.NS" />
              <select className="select" value={caType} onChange={(e) => setCaType(e.target.value as 'DIVIDEND' | 'SPLIT' | 'BONUS')}>
                <option value="DIVIDEND">DIVIDEND</option>
                <option value="SPLIT">SPLIT</option>
                <option value="BONUS">BONUS</option>
              </select>
              <input className="input mono" type="number" step="0.5" value={caRatio} onChange={(e) => setCaRatio(e.target.value)} />
              <input className="input mono" value={caExDate} onChange={(e) => setCaExDate(e.target.value)} placeholder="YYYY-MM-DD" />
            </div>
            <div style={{ display: 'flex', gap: 8 }}>
              <input className="input" value={caDesc} onChange={(e) => setCaDesc(e.target.value)} placeholder="Corporate event description" />
              <button
                className="btn btn-sm btn-primary"
                disabled={busy}
                onClick={() =>
                  void runAction(async () => {
                    await api.adminCreateCorporateAction({
                      symbol: caSymbol,
                      actionType: caType,
                      ratioOrAmount: Number(caRatio),
                      exDate: caExDate,
                      description: caDesc,
                    });
                    setMsg(`Added corporate action for ${caSymbol} (${caType} ex-date ${caExDate}).`);
                  })
                }
              >
                Add Action
              </button>
            </div>
            <textarea className="input mono" rows={3} value={caCsv} onChange={(e) => setCaCsv(e.target.value)} style={{ fontSize: 11 }} />
            <button
              className="btn btn-sm"
              disabled={busy}
              onClick={() =>
                void runAction(async () => {
                  const res = await api.adminImportCorporateActionsCsv(caCsv);
                  setMsg(`Bulk imported ${res.length} corporate actions via CSV.`);
                })
              }
            >
              <Upload size={12} /> Bulk Import Corporate Actions CSV
            </button>
          </div>
        </section>

        {/* NSE Holiday Calendar Manager */}
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">
              <Calendar size={14} color="#00b386" /> NSE Trading Holiday Calendar
            </div>
          </div>
          <div className="panel-body">
            <div style={{ display: 'flex', gap: 8, marginBottom: 10 }}>
              <input className="input mono" style={{ width: 120 }} value={holDate} onChange={(e) => setHolDate(e.target.value)} />
              <input className="input" value={holDesc} onChange={(e) => setHolDesc(e.target.value)} placeholder="Holiday name" />
              <button
                className="btn btn-sm btn-primary"
                disabled={busy}
                onClick={() =>
                  void runAction(async () => {
                    await api.adminUpsertHoliday(holDate, holDesc);
                    setMsg(`Saved NSE holiday on ${holDate}`);
                  })
                }
              >
                Save Holiday
              </button>
            </div>
            <div className="table-wrap" style={{ maxHeight: 200, overflowY: 'auto' }}>
              <table className="data-table">
                <thead>
                  <tr>
                    <th>Date</th>
                    <th>Occasion</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  {(data?.holidays ?? []).map((h) => (
                    <tr key={h.holidayDate}>
                      <td className="mono">{h.holidayDate}</td>
                      <td>{h.description}</td>
                      <td>
                        <button
                          className="btn btn-sm btn-ghost down-text"
                          onClick={() =>
                            void runAction(async () => {
                              await api.adminDeleteHoliday(h.holidayDate);
                              setMsg(`Removed holiday ${h.holidayDate}`);
                            })
                          }
                        >
                          Remove
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </section>
      </div>

      {/* Global Audit Log & Offline Alert Dispatches */}
      <div className="dashboard-two-col">
        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Global Security Audit Trail</div>
          </div>
          <div className="table-wrap" style={{ maxHeight: 240, overflowY: 'auto' }}>
            <table className="data-table">
              <thead>
                <tr>
                  <th>Time</th>
                  <th>User</th>
                  <th>Event</th>
                  <th>Details</th>
                </tr>
              </thead>
              <tbody>
                {(data?.auditLog ?? []).map((a) => (
                  <tr key={a.id}>
                    <td className="mono" style={{ fontSize: 10.5 }}>{formatDateTime(a.createdAt)}</td>
                    <td className="mono">{a.userId ?? '-'}</td>
                    <td><span className="badge badge-neutral mono">{a.eventType}</span></td>
                    <td style={{ whiteSpace: 'normal', fontSize: 11.5 }}>{a.details}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>

        <section className="panel">
          <div className="panel-header">
            <div className="panel-title">Offline Alert Notification Outbox (Email / Web Push)</div>
          </div>
          <div className="table-wrap" style={{ maxHeight: 240, overflowY: 'auto' }}>
            <table className="data-table">
              <thead>
                <tr>
                  <th>Channel</th>
                  <th>Recipient</th>
                  <th>Alert Subject</th>
                  <th>Status</th>
                </tr>
              </thead>
              <tbody>
                {(data?.offlineNotifications ?? []).map((n) => (
                  <tr key={n.id}>
                    <td><span className="badge badge-neutral mono">{n.channel}</span></td>
                    <td className="mono" style={{ fontSize: 11 }}>{n.recipient}</td>
                    <td style={{ whiteSpace: 'normal', fontSize: 11.5 }}>{n.subject}</td>
                    <td><span className="badge badge-up mono">{n.status}</span></td>
                  </tr>
                ))}
                {(data?.offlineNotifications ?? []).length === 0 && (
                  <tr>
                    <td colSpan={4} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 14 }}>
                      Triggered offline price alerts appear here.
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

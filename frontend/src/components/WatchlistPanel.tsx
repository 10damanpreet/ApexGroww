import { Bookmark, Plus, Search, Trash2, Upload } from 'lucide-react';
import { useMemo, useState } from 'react';
import type { StockSnapshot, WatchlistRecord } from '../types';
import { cleanTicker, formatMoney, formatPercent } from '../utils/format';
import { Sparkline } from './Sparkline';

interface WatchlistPanelProps {
  stocks: StockSnapshot[];
  selectedSymbol: string;
  priceDirectionMap: Record<string, 'up' | 'down' | null>;
  watchlists: WatchlistRecord[];
  onCreateWatchlist: (name: string) => Promise<void>;
  onDeleteWatchlist: (watchlistId: number) => Promise<void>;
  onRemoveFromWatchlist: (watchlistId: number, symbol: string) => Promise<void>;
  onSelectSymbol: (symbol: string) => void;
  onImportStocksCsv: (csvContent: string) => Promise<number>;
}

const SAMPLE_IMPORT_CSV = `symbol,companyName,sector,initialPrice,volatility,drift,marketCapBillions
TATAPOWER.NS,Tata Power Co. Ltd.,Energy,415.20,0.0180,0.0002,1310.0
ZOMATO.NS,Eternal Ltd.,Consumer,258.40,0.0230,0.0003,2280.0`;

export function WatchlistPanel({
  stocks,
  selectedSymbol,
  priceDirectionMap,
  watchlists,
  onCreateWatchlist,
  onDeleteWatchlist,
  onRemoveFromWatchlist,
  onSelectSymbol,
  onImportStocksCsv,
}: WatchlistPanelProps) {
  const [search, setSearch] = useState('');
  const [activeListId, setActiveListId] = useState<'ALL' | 'GAINERS' | 'LOSERS' | number>('ALL');
  const [sectorFilter, setSectorFilter] = useState('ALL');
  const [showNewListForm, setShowNewListForm] = useState(false);
  const [newListName, setNewListName] = useState('');
  const [showImportModal, setShowImportModal] = useState(false);
  const [csvText, setCsvText] = useState(SAMPLE_IMPORT_CSV);
  const [importMsg, setImportMsg] = useState<string | null>(null);
  const [importErr, setImportErr] = useState<string | null>(null);
  const [importing, setImporting] = useState(false);

  const sectors = useMemo(() => {
    const set = new Set<string>(stocks.map((s) => s.sector));
    return ['ALL', ...Array.from(set).sort()];
  }, [stocks]);

  const activeWatchlist =
    typeof activeListId === 'number' ? watchlists.find((w) => w.id === activeListId) ?? null : null;

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    const wlSet = activeWatchlist ? new Set(activeWatchlist.symbols) : null;
    const list = stocks.filter((s) => {
      const matchesSector = sectorFilter === 'ALL' || s.sector === sectorFilter;
      const matchesSearch =
        !q ||
        s.symbol.toLowerCase().includes(q) ||
        s.companyName.toLowerCase().includes(q) ||
        s.sector.toLowerCase().includes(q);
      const matchesTab =
        wlSet !== null
          ? wlSet.has(s.symbol)
          : activeListId === 'ALL' ||
            (activeListId === 'GAINERS' && s.changePercent >= 0) ||
            (activeListId === 'LOSERS' && s.changePercent < 0);
      return matchesSector && matchesSearch && matchesTab;
    });
    if (activeListId === 'GAINERS') {
      return [...list].sort((a, b) => b.changePercent - a.changePercent);
    }
    if (activeListId === 'LOSERS') {
      return [...list].sort((a, b) => a.changePercent - b.changePercent);
    }
    return list;
  }, [stocks, search, sectorFilter, activeListId, activeWatchlist]);

  async function handleCreateList(e: React.FormEvent) {
    e.preventDefault();
    if (!newListName.trim()) return;
    await onCreateWatchlist(newListName.trim());
    setNewListName('');
    setShowNewListForm(false);
  }

  async function handleImport(e: React.FormEvent) {
    e.preventDefault();
    setImportErr(null);
    setImportMsg(null);
    setImporting(true);
    try {
      const count = await onImportStocksCsv(csvText);
      setImportMsg(`Imported ${count} stock(s) into live market & H2 database.`);
      setTimeout(() => setShowImportModal(false), 1100);
    } catch (err) {
      setImportErr(err instanceof Error ? err.message : 'Failed to import CSV');
    } finally {
      setImporting(false);
    }
  }

  return (
    <>
      <aside className="panel">
        <div className="panel-header">
          <div className="panel-title">
            <Bookmark size={14} color="#00b386" /> Watchlists ({filtered.length})
          </div>
          <div style={{ display: 'flex', gap: 5 }}>
            <button
              className="btn btn-sm"
              onClick={() => setShowNewListForm((v) => !v)}
              title="Create a named watchlist"
            >
              <Plus size={12} /> List
            </button>
            <button
              className="btn btn-sm"
              onClick={() => {
                setImportErr(null);
                setImportMsg(null);
                setShowImportModal(true);
              }}
              title="Import custom stocks via CSV"
            >
              <Upload size={12} />
            </button>
          </div>
        </div>

        <div className="panel-body" style={{ paddingBottom: 10 }}>
          {showNewListForm && (
            <form onSubmit={handleCreateList} style={{ display: 'flex', gap: 6, marginBottom: 8 }}>
              <input
                className="input"
                placeholder="Watchlist name (e.g. Tech Picks)..."
                value={newListName}
                onChange={(e) => setNewListName(e.target.value)}
              />
              <button type="submit" className="btn btn-sm btn-primary">
                Save
              </button>
            </form>
          )}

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
              placeholder="Filter watchlist..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
          </div>

          {/* Named Custom Watchlists + Market Movers */}
          <div className="sector-pills">
            <button
              className={`sector-pill ${activeListId === 'ALL' ? 'active' : ''}`}
              onClick={() => setActiveListId('ALL')}
            >
              All Stocks
            </button>
            {watchlists.map((wl) => (
              <button
                key={wl.id}
                className={`sector-pill ${activeListId === wl.id ? 'active' : ''}`}
                onClick={() => setActiveListId(wl.id)}
              >
                {wl.name} ({wl.symbols.length})
              </button>
            ))}
            <button
              className={`sector-pill ${activeListId === 'GAINERS' ? 'active' : ''}`}
              onClick={() => setActiveListId('GAINERS')}
            >
              Gainers
            </button>
            <button
              className={`sector-pill ${activeListId === 'LOSERS' ? 'active' : ''}`}
              onClick={() => setActiveListId('LOSERS')}
            >
              Losers
            </button>
          </div>

          {activeWatchlist && watchlists.length > 1 && (
            <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 6 }}>
              <button
                className="btn btn-sm btn-ghost"
                style={{ color: 'var(--down)', fontSize: 11 }}
                onClick={() => {
                  const id = activeWatchlist.id;
                  setActiveListId('ALL');
                  void onDeleteWatchlist(id);
                }}
              >
                <Trash2 size={11} /> Delete &quot;{activeWatchlist.name}&quot;
              </button>
            </div>
          )}

          <div className="sector-pills">
            {sectors.slice(0, 6).map((sec) => (
              <button
                key={sec}
                className={`sector-pill ${sectorFilter === sec ? 'active' : ''}`}
                onClick={() => setSectorFilter(sec)}
              >
                {sec}
              </button>
            ))}
          </div>
        </div>

        <div className="watchlist-scroll">
          {filtered.map((stock) => {
            const up = stock.changePercent >= 0;
            const dir = priceDirectionMap[stock.symbol];
            const flashClass = dir === 'up' ? 'flash-up' : dir === 'down' ? 'flash-down' : '';
            return (
              <div
                key={stock.symbol}
                className={`stock-row ${selectedSymbol === stock.symbol ? 'selected' : ''} ${flashClass}`}
                onClick={() => onSelectSymbol(stock.symbol)}
              >
                <div style={{ minWidth: 0 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 5 }}>
                    <span style={{ fontWeight: 700, fontSize: 13 }}>{cleanTicker(stock.symbol)}</span>
                    <span className="badge badge-neutral" style={{ fontSize: 9.5, padding: '1px 5px' }}>
                      {stock.exchange}
                    </span>
                  </div>
                  <div
                    style={{
                      fontSize: 11,
                      color: 'var(--text-secondary)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {stock.companyName}
                  </div>
                </div>

                <Sparkline values={stock.sparkline} positive={up} width={56} height={22} />

                <div style={{ textAlign: 'right', display: 'flex', alignItems: 'center', gap: 6 }}>
                  <div>
                    <div className="mono stock-live-price" style={{ fontWeight: 600, fontSize: 12.5 }}>
                      {formatMoney(stock.currentPrice, stock.currency)}
                    </div>
                    <span className={`badge mono ${up ? 'badge-up' : 'badge-down'}`}>
                      {formatPercent(stock.changePercent)}
                    </span>
                  </div>
                  {activeWatchlist && (
                    <button
                      type="button"
                      className="btn btn-sm btn-ghost"
                      style={{ padding: '2px 4px', color: 'var(--text-muted)' }}
                      title={`Remove from ${activeWatchlist.name}`}
                      onClick={(e) => {
                        e.stopPropagation();
                        void onRemoveFromWatchlist(activeWatchlist.id, stock.symbol);
                      }}
                    >
                      ×
                    </button>
                  )}
                </div>
              </div>
            );
          })}
          {filtered.length === 0 && (
            <div style={{ padding: 20, textAlign: 'center', color: 'var(--text-muted)' }}>
              {activeWatchlist
                ? `No stocks saved in "${activeWatchlist.name}". Use "+ Watchlist" on any stock chart to add one.`
                : 'No stocks match current filters.'}
            </div>
          )}
        </div>
      </aside>

      {showImportModal && (
        <div className="modal-backdrop" onClick={() => setShowImportModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="panel-header">
              <div className="panel-title">
                <Upload size={15} /> Import Stocks from CSV
              </div>
              <button className="btn btn-sm btn-ghost" onClick={() => setShowImportModal(false)}>
                Close
              </button>
            </div>
            <form className="panel-body" onSubmit={handleImport}>
              <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginBottom: 8 }}>
                Format: <code className="mono">symbol,companyName,sector,initialPrice,volatility,drift,marketCapBillions</code>
              </div>
              <textarea
                className="textarea mono"
                rows={5}
                value={csvText}
                onChange={(e) => setCsvText(e.target.value)}
              />
              {importErr && <div className="alert-error">{importErr}</div>}
              {importMsg && <div className="alert-success">{importMsg}</div>}
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 12 }}>
                <button type="button" className="btn" onClick={() => setShowImportModal(false)}>
                  Cancel
                </button>
                <button type="submit" className="btn btn-primary" disabled={importing}>
                  {importing ? 'Importing...' : 'Import & Register'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </>
  );
}

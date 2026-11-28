import { ArrowDownCircle, ArrowUpCircle, Clock, Info, ShieldCheck } from 'lucide-react';
import { useEffect, useState } from 'react';
import { api } from '../api';
import type {
  ChargesBreakdown,
  MarketFeedMode,
  MarketSessionStatus,
  OrderSide,
  OrderType,
  OrderValidity,
  PortfolioSummary,
  ProductType,
  StockSnapshot,
  TransactionRecord,
} from '../types';
import { cleanTicker, formatMoney } from '../utils/format';

interface OrderTicketProps {
  stock: StockSnapshot | undefined;
  portfolio: PortfolioSummary | null;
  marketRunning: boolean;
  feedMode: MarketFeedMode;
  sessionStatus: MarketSessionStatus | null;
  presetOrderType?: OrderType | null;
  presetSide?: OrderSide | null;
  onOpenIndexFund?: (schemeCode: string) => void;
  onPlaceOrder: (payload: {
    symbol: string;
    side: OrderSide;
    orderType: OrderType;
    productType: ProductType;
    validity: OrderValidity;
    quantity: number;
    limitPrice: number | null;
  }) => Promise<TransactionRecord>;
}

export function OrderTicket({
  stock,
  portfolio,
  marketRunning,
  feedMode,
  sessionStatus,
  presetOrderType,
  presetSide,
  onOpenIndexFund,
  onPlaceOrder,
}: OrderTicketProps) {
  const [side, setSide] = useState<OrderSide>('BUY');
  const [orderType, setOrderType] = useState<OrderType>('MARKET');
  const [productType, setProductType] = useState<ProductType>('CNC');
  const [validity, setValidity] = useState<OrderValidity>('DAY');
  const [amoWithLimit, setAmoWithLimit] = useState(false);
  const [quantityStr, setQuantityStr] = useState('5');
  const [limitPriceStr, setLimitPriceStr] = useState('');
  const [chargesPreview, setChargesPreview] = useState<ChargesBreakdown | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [successMsg, setSuccessMsg] = useState<string | null>(null);

  const exchangeOpen = sessionStatus?.exchangeOpen ?? true;
  const isRealClosed = feedMode === 'REAL_LIVE' && !exchangeOpen;

  useEffect(() => {
    if (presetSide) setSide(presetSide);
    if (presetOrderType) setOrderType(presetOrderType);
  }, [presetSide, presetOrderType]);

  useEffect(() => {
    if (isRealClosed && orderType === 'MARKET') {
      setOrderType('AMO');
    } else if (!isRealClosed && orderType === 'AMO') {
      setOrderType('MARKET');
    }
  }, [isRealClosed]);

  useEffect(() => {
    if (stock && (orderType === 'LIMIT' || orderType === 'STOP_LOSS' || (orderType === 'AMO' && amoWithLimit))) {
      // Snap initial target price cleanly to Rs 0.05 tick increment
      const snapped = (Math.round(stock.currentPrice * 20) / 20).toFixed(2);
      setLimitPriceStr(snapped);
    }
  }, [stock?.symbol, orderType, amoWithLimit]);

  const currency = stock?.currency ?? 'INR';
  const quantity = Math.max(0, Math.floor(Number(quantityStr) || 0));
  const currentPrice = stock?.currentPrice ?? 0;
  const fillMarketQuote = side === 'BUY' ? (stock?.askPrice ?? currentPrice) : (stock?.bidPrice ?? currentPrice);
  const usesTargetPrice = orderType === 'LIMIT' || orderType === 'STOP_LOSS' || (orderType === 'AMO' && amoWithLimit);
  const effectivePrice =
    usesTargetPrice && Number(limitPriceStr) > 0 ? Number(limitPriceStr) : fillMarketQuote;
  const estimatedGross = quantity * effectivePrice;
  const diffPct = currentPrice > 0 && usesTargetPrice ? ((effectivePrice - currentPrice) / currentPrice) * 100 : 0;

  useEffect(() => {
    if (!stock || stock.symbol.startsWith('^') || quantity <= 0 || effectivePrice <= 0) {
      setChargesPreview(null);
      return;
    }
    let active = true;
    const t = setTimeout(() => {
      api
        .previewCharges({
          side,
          productType,
          symbol: stock.symbol,
          price: effectivePrice,
          quantity,
        })
        .then((res) => {
          if (active) setChargesPreview(res);
        })
        .catch(() => {
          if (active) setChargesPreview(null);
        });
    }, 150);
    return () => {
      active = false;
      clearTimeout(t);
    };
  }, [stock?.symbol, side, productType, effectivePrice, quantity]);

  const cashBalance = portfolio?.availableCashBalance ?? portfolio?.cashBalance ?? 0;
  const reservedCash = portfolio?.reservedCash ?? 0;
  const currentHolding = portfolio?.positions.find((p) => p.symbol === stock?.symbol);
  const ownedShares = currentHolding?.availableQuantity ?? currentHolding?.quantity ?? 0;
  const blockedShares = currentHolding?.reservedQuantity ?? 0;
  const maxBuyShares = effectivePrice > 0 ? Math.floor((cashBalance * 0.995) / effectivePrice) : 0;

  function applyFraction(fraction: number) {
    const cap = side === 'BUY' ? maxBuyShares : ownedShares;
    const target = cap > 0 ? Math.max(1, Math.floor(cap * fraction)) : 0;
    setQuantityStr(String(target));
  }

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!stock) return;
    setErrorMsg(null);
    setSuccessMsg(null);
    setSubmitting(true);
    try {
      const tx = await onPlaceOrder({
        symbol: stock.symbol,
        side,
        orderType,
        productType,
        validity,
        quantity,
        limitPrice: usesTargetPrice ? Number(limitPriceStr) : null,
      });
      if (tx.status === 'PENDING') {
        const label =
          tx.orderType === 'AMO'
            ? 'Advance (AMO) order queued'
            : tx.orderType === 'STOP_LOSS'
              ? 'GTT / Stop-Loss order armed'
              : 'Limit order placed';
        setSuccessMsg(
          `${label} #${tx.id} (${productType}/${validity}): ${tx.side} ${tx.quantity} ${cleanTicker(tx.symbol)}${
            tx.limitPrice ? ` @ ${formatMoney(tx.limitPrice, currency)}` : ' (at Market Open)'
          }`
        );
      } else {
        const feeText = tx.charges ? ` · Charges ${formatMoney(tx.charges.totalCharges, currency)}` : '';
        setSuccessMsg(
          `Executed #${tx.id} (${tx.productType ?? productType}): ${tx.side} ${tx.quantity} ${cleanTicker(tx.symbol)} @ ${formatMoney(tx.executedPrice, currency)}${feeText}`
        );
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Order execution failed');
    } finally {
      setSubmitting(false);
    }
  }

  if (stock?.symbol.startsWith('^')) {
    const isSensex = stock.symbol === '^BSESN';
    const targetFundCode = isSensex ? '119065' : '120716';
    const targetFundName = isSensex
      ? 'HDFC BSE Sensex Index Fund Direct - Growth'
      : 'UTI Nifty 50 Index Fund Direct - Growth';
    return (
      <aside className="panel">
        <div className="panel-header">
          <div className="panel-title">{stock.companyName} Index</div>
          <span className="badge badge-neutral">{stock.exchange}</span>
        </div>
        <div className="panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)', lineHeight: 1.55 }}>
            Market benchmarks like <strong>{stock.companyName}</strong> cannot be bought directly as a single share.
            Check live Technicals, Moving Averages, Pivot Support/Resistance, and News — or start a SIP
            in a low-cost Index Mutual Fund tracking {stock.companyName}:
          </p>
          <div className="order-summary-box" style={{ margin: 0 }}>
            <div style={{ fontWeight: 700, fontSize: 13 }}>{targetFundName}</div>
            <div style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
              Direct Plan · Expense Ratio ~0.20% · SIP from ₹100/month
            </div>
          </div>
          {onOpenIndexFund && (
            <button
              type="button"
              className="btn btn-primary"
              style={{ width: '100%', padding: '10px 14px' }}
              onClick={() => onOpenIndexFund(targetFundCode)}
            >
              Invest / Start SIP in {stock.companyName} Fund
            </button>
          )}
        </div>
      </aside>
    );
  }

  const lowerBand = stock ? stock.previousClose * 0.8 : 0;
  const upperBand = stock ? stock.previousClose * 1.2 : 0;

  return (
    <aside className="panel">
      <div className="panel-header">
        <div className="panel-title">
          {stock ? `${cleanTicker(stock.symbol)} · ${stock.exchange}` : 'Order Ticket'}
        </div>
        <span className={`badge ${productType === 'CNC' ? 'badge-up' : 'badge-warn'}`}>
          {productType === 'CNC' ? 'Delivery · ₹0 Brok' : 'MIS · 3:15 PM Sq-Off'}
        </span>
      </div>

      <form className="panel-body" onSubmit={handleSubmit}>
        <div className="segmented" style={{ marginBottom: 10 }}>
          <button
            type="button"
            className={`seg-btn ${side === 'BUY' ? 'buy-active' : ''}`}
            onClick={() => {
              setSide('BUY');
              setErrorMsg(null);
            }}
          >
            BUY
          </button>
          <button
            type="button"
            className={`seg-btn ${side === 'SELL' ? 'sell-active' : ''}`}
            onClick={() => {
              setSide('SELL');
              setErrorMsg(null);
            }}
          >
            SELL
          </button>
        </div>

        {/* Product Type (Delivery CNC vs Intraday MIS) & Validity (DAY vs GTC) */}
        <div style={{ display: 'flex', gap: 6, marginBottom: 10 }}>
          <div className="segmented" style={{ flex: 1.4, padding: 3 }}>
            <button
              type="button"
              className={`seg-btn ${productType === 'CNC' ? 'type-active' : ''}`}
              style={{ padding: '5px 4px', fontSize: 11 }}
              onClick={() => setProductType('CNC')}
              title="Delivery: Hold across days, FIFO STCG/LTCG tax lots"
            >
              Delivery (CNC)
            </button>
            <button
              type="button"
              className={`seg-btn ${productType === 'MIS' ? 'type-active' : ''}`}
              style={{ padding: '5px 4px', fontSize: 11 }}
              onClick={() => setProductType('MIS')}
              title="Intraday: Auto squares off at 3:15 PM IST"
            >
              Intraday (MIS)
            </button>
          </div>
          <div className="segmented" style={{ flex: 0.9, padding: 3 }}>
            <button
              type="button"
              className={`seg-btn ${validity === 'DAY' ? 'type-active' : ''}`}
              style={{ padding: '5px 4px', fontSize: 11 }}
              onClick={() => setValidity('DAY')}
            >
              DAY
            </button>
            <button
              type="button"
              className={`seg-btn ${validity === 'GTC' ? 'type-active' : ''}`}
              style={{ padding: '5px 4px', fontSize: 11 }}
              onClick={() => setValidity('GTC')}
            >
              GTC
            </button>
          </div>
        </div>

        {/* 4 Groww Order Modes */}
        <div
          style={{
            display: 'grid',
            gridTemplateColumns: 'repeat(4, 1fr)',
            gap: 4,
            background: 'var(--bg-elevated)',
            padding: 4,
            borderRadius: 9,
            border: '1px solid var(--border-subtle)',
            marginBottom: 12,
          }}
        >
          {([
            { id: 'MARKET', label: 'Market' },
            { id: 'LIMIT', label: 'Limit' },
            { id: 'STOP_LOSS', label: 'GTT/SL' },
            { id: 'AMO', label: 'AMO' },
          ] as const).map((m) => (
            <button
              key={m.id}
              type="button"
              className={`seg-btn ${orderType === m.id ? 'type-active' : ''}`}
              style={{ padding: '6px 4px', fontSize: 11.5 }}
              onClick={() => {
                setOrderType(m.id);
                setErrorMsg(null);
              }}
            >
              {m.label}
            </button>
          ))}
        </div>

        {orderType === 'AMO' && (
          <div
            style={{
              padding: '8px 10px',
              borderRadius: 8,
              background: 'var(--brand-soft)',
              border: '1px solid var(--up-border)',
              fontSize: 11.5,
              marginBottom: 10,
            }}
          >
            <div style={{ fontWeight: 700, display: 'flex', alignItems: 'center', gap: 5 }}>
              <Clock size={12} /> Advance Order (After-Market Booking)
            </div>
            <div style={{ color: 'var(--text-secondary)', marginTop: 2 }}>
              Queued cleanly for market open (or execute anytime from Orders &amp; Statements).
            </div>
            <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, marginTop: 6, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={amoWithLimit}
                onChange={(e) => setAmoWithLimit(e.target.checked)}
              />
              <span>Book with Target Limit Price</span>
            </label>
          </div>
        )}

        {productType === 'MIS' && (
          <div
            style={{
              padding: '7px 10px',
              borderRadius: 8,
              background: 'var(--warn-bg)',
              border: '1px solid rgba(217,119,6,0.35)',
              fontSize: 11,
              color: 'var(--text-primary)',
              marginBottom: 10,
              display: 'flex',
              alignItems: 'center',
              gap: 6,
            }}
          >
            <Info size={13} color="#d97706" />
            Intraday (MIS) positions auto-square-off at 3:15 PM IST.
          </div>
        )}

        <label style={{ display: 'block', marginBottom: 10 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 4 }}>
            <span className="stat-cell-label">Qty {stock?.exchange ?? 'NSE'}</span>
            <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
              {side === 'BUY' ? `Max: ${maxBuyShares}` : `Holding: ${ownedShares}`}
            </span>
          </div>
          <input
            className="input mono"
            type="number"
            min="1"
            step="1"
            required
            value={quantityStr}
            onChange={(e) => setQuantityStr(e.target.value)}
          />
        </label>

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(4, 1fr)', gap: 6, marginBottom: 12 }}>
          {[
            { label: '10%', frac: 0.1 },
            { label: '25%', frac: 0.25 },
            { label: '50%', frac: 0.5 },
            { label: 'MAX', frac: 1 },
          ].map((btn) => (
            <button key={btn.label} type="button" className="btn btn-sm" onClick={() => applyFraction(btn.frac)}>
              {btn.label}
            </button>
          ))}
        </div>

        {usesTargetPrice && (
          <label style={{ display: 'block', marginBottom: 10 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 4 }}>
              <span className="stat-cell-label">
                {orderType === 'STOP_LOSS' ? 'Trigger Price' : 'Limit Price'} (Tick ₹0.05)
              </span>
              <span className={`mono ${diffPct >= 0 ? 'up-text' : 'down-text'}`} style={{ fontSize: 11 }}>
                {diffPct >= 0 ? '+' : ''}
                {diffPct.toFixed(2)}% vs LTP
              </span>
            </div>
            <input
              className="input mono"
              type="number"
              min="0.05"
              step="0.05"
              required
              value={limitPriceStr}
              onChange={(e) => setLimitPriceStr(e.target.value)}
            />
            {stock && (
              <div className="mono" style={{ fontSize: 10.5, color: 'var(--text-muted)', marginTop: 3 }}>
                Circuit Band (±20%): {formatMoney(lowerBand, currency)} – {formatMoney(upperBand, currency)}
              </div>
            )}
          </label>
        )}

        <div className="order-summary-box">
          <div className="order-summary-row">
            <span style={{ color: 'var(--text-secondary)' }}>
              {usesTargetPrice ? 'Target / Trigger' : side === 'BUY' ? 'Ask Quote (Fill)' : 'Bid Quote (Fill)'}
            </span>
            <span className="mono">{formatMoney(effectivePrice, currency)}</span>
          </div>
          <div className="order-summary-row">
            <span style={{ color: 'var(--text-secondary)' }}>Trade Value (Gross)</span>
            <span className="mono">{formatMoney(estimatedGross, currency)}</span>
          </div>
          <div className="order-summary-row">
            <span style={{ color: 'var(--text-secondary)' }}>
              Est. Brokerage + STT + GST + Stamp {productType === 'CNC' && side === 'SELL' ? '+ DP' : ''}
            </span>
            <span className="mono" style={{ fontSize: 11.5 }}>
              {chargesPreview ? formatMoney(chargesPreview.totalCharges, currency) : '₹0.00'}
            </span>
          </div>
          <div
            className="order-summary-row"
            style={{ paddingTop: 5, borderTop: '1px dashed var(--border-subtle)', fontWeight: 700 }}
          >
            <span>{side === 'BUY' ? 'Net Required' : 'Net Receivable'}</span>
            <span className="mono">
              {formatMoney(chargesPreview ? chargesPreview.netAmount : estimatedGross, currency)}
            </span>
          </div>
          <div className="order-summary-row">
            <span style={{ color: 'var(--text-secondary)' }}>Free Cash / Free Held</span>
            <span className="mono">{formatMoney(cashBalance)} · {ownedShares} sh</span>
          </div>
          {(reservedCash > 0 || blockedShares > 0) && (
            <div className="order-summary-row">
              <span style={{ color: 'var(--warn)' }}>Blocked in Pending</span>
              <span className="mono" style={{ color: 'var(--warn)' }}>
                {formatMoney(reservedCash)} · {blockedShares} sh
              </span>
            </div>
          )}
        </div>

        <button
          type="submit"
          className={`btn ${side === 'BUY' ? 'btn-up' : 'btn-down'}`}
          style={{ width: '100%', padding: '11px 14px', fontSize: 13.5 }}
          disabled={submitting || !stock || quantity <= 0}
        >
          {side === 'BUY' ? <ArrowUpCircle size={15} /> : <ArrowDownCircle size={15} />}
          {submitting
            ? 'Processing...'
            : orderType === 'AMO'
              ? `Book AMO ${side} (${quantity} ${stock ? cleanTicker(stock.symbol) : ''})`
              : `${side} ${quantity} ${stock ? cleanTicker(stock.symbol) : ''} (${productType})`}
        </button>

        {chargesPreview && (
          <div
            style={{
              marginTop: 8,
              fontSize: 10.5,
              color: 'var(--text-muted)',
              display: 'flex',
              alignItems: 'center',
              gap: 4,
            }}
          >
            <ShieldCheck size={12} color="#00b386" />
            Brok {formatMoney(chargesPreview.brokerage, currency)} · STT {formatMoney(chargesPreview.stt, currency)} · GST{' '}
            {formatMoney(chargesPreview.gst, currency)} · DP {formatMoney(chargesPreview.dpCharge, currency)}
          </div>
        )}

        {!marketRunning && (
          <div
            className="alert-error"
            style={{ background: 'var(--warn-bg)', borderColor: 'rgba(217,119,6,0.35)', color: 'var(--warn)' }}
          >
            Feed is paused — click Resume in the top bar before placing orders.
          </div>
        )}
        {errorMsg && <div className="alert-error">{errorMsg}</div>}
        {successMsg && <div className="alert-success">{successMsg}</div>}
      </form>
    </aside>
  );
}

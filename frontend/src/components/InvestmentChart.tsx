import { AreaSeries, createChart, LineSeries, type UTCTimestamp } from 'lightweight-charts';
import { useEffect, useMemo, useRef, useState } from 'react';
import type { ChartRange, PortfolioHistoryPoint } from '../types';
import { buildRobustChartOptions } from '../utils/chartHelpers';
import { formatMoney, formatPercent, formatSignedMoney } from '../utils/format';

interface InvestmentChartProps {
  points: PortfolioHistoryPoint[];
  range: ChartRange;
  theme: 'light' | 'dark';
  loading: boolean;
  liveCurrentValue?: number;
  liveInvestedValue?: number;
  liveReturnsValue?: number;
  liveReturnsPercent?: number;
  onChangeRange: (range: ChartRange) => void;
}

const RANGES: ChartRange[] = ['1D', '1W', '1M', '1Y', '5Y'];

export function InvestmentChart({
  points,
  range,
  theme,
  loading,
  liveCurrentValue,
  liveInvestedValue,
  liveReturnsValue,
  liveReturnsPercent,
  onChangeRange,
}: InvestmentChartProps) {
  const [hovered, setHovered] = useState<PortfolioHistoryPoint | null>(null);
  const containerRef = useRef<HTMLDivElement>(null);

  const cleanPoints = useMemo(() => {
    const bySec = new Map<number, PortfolioHistoryPoint>();
    for (const p of points) {
      const sec = Math.floor(new Date(p.timestamp).getTime() / 1000);
      if (!Number.isNaN(sec) && sec > 0) {
        bySec.set(sec, p);
      }
    }
    const sorted = Array.from(bySec.entries())
      .sort((a, b) => a[0] - b[0])
      .map(([sec, p]) => ({ time: sec as UTCTimestamp, pt: p }));
    if (sorted.length > 0 && liveCurrentValue !== undefined && liveInvestedValue !== undefined) {
      const last = sorted[sorted.length - 1];
      sorted[sorted.length - 1] = {
        ...last,
        pt: {
          ...last.pt,
          currentValue: liveCurrentValue,
          investedValue: liveInvestedValue,
          returnsValue: liveReturnsValue ?? Number((liveCurrentValue - liveInvestedValue).toFixed(2)),
          returnsPercent:
            liveReturnsPercent ??
            (liveInvestedValue > 0
              ? Number((((liveCurrentValue - liveInvestedValue) * 100) / liveInvestedValue).toFixed(2))
              : 0),
        },
      };
    }
    return sorted;
  }, [points, liveCurrentValue, liveInvestedValue, liveReturnsValue, liveReturnsPercent]);

  const activePoint = hovered ?? (cleanPoints.length > 0 ? cleanPoints[cleanPoints.length - 1].pt : null);
  const isUp = (activePoint?.returnsValue ?? 0) >= 0;
  const lineColor = isUp ? '#00b386' : '#eb5b3c';

  useEffect(() => {
    const el = containerRef.current;
    if (!el || cleanPoints.length === 0) return;

    const chart = createChart(
      el,
      buildRobustChartOptions({
        theme,
        height: 235,
        widthFallback: el.clientWidth || 680,
        timeVisible: range === '1D' || range === '1W',
        bottomMargin: 0.1,
      })
    );

    const currentSeries = chart.addSeries(AreaSeries, {
      lineColor,
      topColor: isUp ? 'rgba(0, 179, 134, 0.24)' : 'rgba(235, 91, 60, 0.24)',
      bottomColor: isUp ? 'rgba(0, 179, 134, 0.01)' : 'rgba(235, 91, 60, 0.01)',
      lineWidth: 2,
    });
    currentSeries.setData(cleanPoints.map((c) => ({ time: c.time, value: c.pt.currentValue })));

    const investedSeries = chart.addSeries(LineSeries, {
      color: '#64748b',
      lineWidth: 1,
      lineStyle: 2,
      priceLineVisible: false,
    });
    investedSeries.setData(cleanPoints.map((c) => ({ time: c.time, value: c.pt.investedValue })));

    chart.timeScale().fitContent();
    chart.subscribeCrosshairMove((param) => {
      if (!param.time) {
        setHovered(null);
        return;
      }
      const match = cleanPoints.find((c) => c.time === param.time);
      setHovered(match ? match.pt : null);
    });

    const ro = new ResizeObserver(() => {
      chart.timeScale().fitContent();
    });
    ro.observe(el);

    return () => {
      ro.disconnect();
      chart.remove();
    };
  }, [cleanPoints, range, theme, lineColor, isUp]);

  return (
    <div className="panel" style={{ marginBottom: 16 }}>
      <div className="panel-header">
        <div>
          <div className="panel-title">Portfolio Investment Chart (Current Value vs Invested)</div>
          {activePoint && (
            <div className="mono" style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 3 }}>
              {activePoint.label} · Current:{' '}
              <strong style={{ color: 'var(--text-primary)' }}>{formatMoney(activePoint.currentValue)}</strong> ·
              Invested: <strong>{formatMoney(activePoint.investedValue)}</strong> · Net:{' '}
              <span className={isUp ? 'up-text' : 'down-text'} style={{ fontWeight: 700 }}>
                {formatSignedMoney(activePoint.returnsValue)} ({formatPercent(activePoint.returnsPercent)})
              </span>
            </div>
          )}
        </div>

        <div className="control-group">
          {RANGES.map((r) => (
            <button
              key={r}
              className={`btn btn-sm btn-ghost ${range === r ? 'active' : ''}`}
              onClick={() => onChangeRange(r)}
            >
              {r}
            </button>
          ))}
        </div>
      </div>

      <div className="panel-body" style={{ paddingTop: 10 }}>
        {loading && cleanPoints.length === 0 ? (
          <div style={{ padding: 36, textAlign: 'center', color: 'var(--text-muted)' }}>
            Loading investment growth chart...
          </div>
        ) : (
          <div ref={containerRef} className="chart-canvas-host" style={{ height: 235 }} />
        )}

        <div style={{ display: 'flex', gap: 16, fontSize: 11.5, color: 'var(--text-secondary)', marginTop: 8 }}>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
            <span style={{ width: 12, height: 3, background: lineColor, display: 'inline-block', borderRadius: 2 }} />
            Current Value
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
            <span style={{ width: 12, height: 0, borderTop: '2px dashed #64748b', display: 'inline-block' }} />
            Invested Capital
          </span>
        </div>
      </div>
    </div>
  );
}

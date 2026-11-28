import { ColorType, type DeepPartial, type ChartOptions, TickMarkType, type Time } from 'lightweight-charts';

function toDateFromChartTime(time: Time): Date | null {
  if (typeof time === 'number') {
    return new Date(time * 1000);
  }
  if (typeof time === 'string') {
    const parsed = new Date(time);
    return Number.isNaN(parsed.getTime()) ? null : parsed;
  }
  if (time && typeof time === 'object' && 'year' in time) {
    return new Date(Date.UTC(time.year, time.month - 1, time.day));
  }
  return null;
}

/** Formats TradingView X-axis tick labels strictly in IST (<= 8 chars to avoid overlap). */
export function formatIstTickMark(time: Time, tickMarkType: TickMarkType): string | null {
  const date = toDateFromChartTime(time);
  if (!date) return null;

  if (tickMarkType === TickMarkType.Year) {
    return date.toLocaleDateString('en-IN', { timeZone: 'Asia/Kolkata', year: 'numeric' });
  }
  if (tickMarkType === TickMarkType.Month) {
    return date.toLocaleDateString('en-IN', { timeZone: 'Asia/Kolkata', month: 'short', year: '2-digit' });
  }
  if (tickMarkType === TickMarkType.DayOfMonth) {
    return date.toLocaleDateString('en-IN', { timeZone: 'Asia/Kolkata', day: 'numeric', month: 'short' });
  }
  return date.toLocaleTimeString('en-IN', {
    timeZone: 'Asia/Kolkata',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  });
}

/** Formats TradingView crosshair tooltip timestamps in IST. */
export function formatIstCrosshairTime(time: Time, includeTime: boolean): string {
  const date = toDateFromChartTime(time);
  if (!date) return '';
  if (!includeTime) {
    return date.toLocaleDateString('en-IN', {
      timeZone: 'Asia/Kolkata',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
    });
  }
  return date.toLocaleString('en-IN', {
    timeZone: 'Asia/Kolkata',
    day: '2-digit',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
    hour12: true,
  });
}

/**
 * Shared Groww-style TradingView chart configuration:
 * - autoSize + fitContent guarantees crisp responsive sizing
 * - handleScroll: false & handleScale: false prevents accidental two-finger trackpad/pinch shrinking
 * - IST (Asia/Kolkata) X-axis & crosshair timestamps
 */
export function buildRobustChartOptions(params: {
  theme: 'light' | 'dark';
  height: number;
  widthFallback?: number;
  timeVisible: boolean;
  bottomMargin?: number;
}): DeepPartial<ChartOptions> {
  const isDark = params.theme === 'dark';
  return {
    autoSize: true,
    height: params.height,
    width: params.widthFallback ?? 640,
    handleScroll: false,
    handleScale: false,
    layout: {
      background: { type: ColorType.Solid, color: isDark ? '#121824' : '#ffffff' },
      textColor: isDark ? '#94a3b8' : '#686b7d',
      fontFamily: 'Inter, system-ui, sans-serif',
      fontSize: 11,
    },
    grid: {
      vertLines: { color: isDark ? 'rgba(148,163,184,0.06)' : 'rgba(15,23,42,0.04)' },
      horzLines: { color: isDark ? 'rgba(148,163,184,0.06)' : 'rgba(15,23,42,0.04)' },
    },
    rightPriceScale: {
      borderColor: isDark ? '#222e42' : '#e5e9f0',
      scaleMargins: { top: 0.1, bottom: params.bottomMargin ?? 0.12 },
    },
    timeScale: {
      borderColor: isDark ? '#222e42' : '#e5e9f0',
      fixLeftEdge: true,
      fixRightEdge: true,
      lockVisibleTimeRangeOnResize: true,
      rightOffset: 0,
      timeVisible: params.timeVisible,
      secondsVisible: false,
      tickMarkFormatter: formatIstTickMark,
    },
    localization: {
      locale: 'en-IN',
      timeFormatter: (time: Time) => formatIstCrosshairTime(time, params.timeVisible),
    },
    crosshair: {
      vertLine: { color: '#94a3b8', width: 1, style: 2 },
      horzLine: { color: '#94a3b8', width: 1, style: 2 },
    },
  };
}

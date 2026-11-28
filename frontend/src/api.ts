import type {
  AdminOverview,
  AlertNotification,
  ApiErrorPayload,
  ChargesBreakdown,
  ChartRange,
  CopilotAnswer,
  CorporateAction,
  ExternalHolding,
  FinancialGoal,
  MarketFeedMode,
  MarketOverview,
  MarketRulesConfig,
  MarketSnapshotPayload,
  MfAiInsights,
  MutualFundHolding,
  MutualFundInfo,
  NseHoliday,
  OrderSide,
  OrderType,
  OrderValidity,
  OtpIssueResult,
  PortfolioAiInsights,
  PortfolioHistoryPoint,
  PortfolioSummary,
  PriceAlert,
  PriceTick,
  ProductType,
  SecurityAuditEntry,
  SipPlan,
  StockInsightsResponse,
  StockSearchResult,
  StockSnapshot,
  TaxPnlReport,
  TransactionRecord,
  UserAccountSnapshot,
  WatchlistRecord,
} from './types';

const AUTH_TOKEN_KEY = 'apexgroww_bearer_token_v1';

export class ApiRequestError extends Error {
  readonly errorCode: string;
  readonly status: number;

  constructor(payload: ApiErrorPayload) {
    super(payload.message);
    this.errorCode = payload.errorCode;
    this.status = payload.status;
  }
}

export function getAuthToken(): string | null {
  try {
    return localStorage.getItem(AUTH_TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setAuthToken(token: string | null) {
  try {
    if (token) {
      localStorage.setItem(AUTH_TOKEN_KEY, token);
    } else {
      localStorage.removeItem(AUTH_TOKEN_KEY);
    }
  } catch {
    // Ignore storage errors
  }
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const token = getAuthToken();
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...((init?.headers as Record<string, string> | undefined) ?? {}),
  };

  const response = await fetch(url, {
    ...init,
    headers,
  });

  if (!response.ok) {
    let errPayload: ApiErrorPayload = {
      status: response.status,
      errorCode: 'HTTP_ERROR',
      message: `Request failed with status ${response.status}`,
    };
    try {
      errPayload = (await response.json()) as ApiErrorPayload;
    } catch {
      // Keep fallback
    }
    if (response.status === 401 && url !== '/api/users/login' && url !== '/api/users') {
      setAuthToken(null);
    }
    throw new ApiRequestError(errPayload);
  }

  return (await response.json()) as T;
}

async function triggerAuthenticatedDownload(url: string, fallbackName: string): Promise<{ fileName: string; savedPath: string }> {
  const token = getAuthToken();
  const res = await fetch(url, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
  });
  if (!res.ok) {
    throw new Error(`Download failed (${res.status})`);
  }
  const savedPath = res.headers.get('X-Saved-File-Path') ?? `data/exports/${fallbackName}`;
  const cd = res.headers.get('Content-Disposition') ?? '';
  const match = cd.match(/filename="([^"]+)"/);
  const fileName = match ? match[1] : fallbackName;
  const blob = await res.blob();
  const objUrl = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objUrl;
  a.download = fileName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(objUrl);
  return { fileName, savedPath };
}

export const api = {
  getSystemHealth: () => requestJson<Record<string, unknown>>('/api/health'),

  getMarketSnapshot: () => requestJson<MarketSnapshotPayload>('/api/market/snapshot'),

  getMarketOverview: () => requestJson<MarketOverview>('/api/market/overview'),

  screenStocks: (params: {
    sector?: string;
    maxPe?: string;
    minRoe?: string;
    minDivYield?: string;
    sortBy?: string;
  }) => {
    const qs = new URLSearchParams();
    if (params.sector) qs.set('sector', params.sector);
    if (params.maxPe) qs.set('maxPe', params.maxPe);
    if (params.minRoe) qs.set('minRoe', params.minRoe);
    if (params.minDivYield) qs.set('minDivYield', params.minDivYield);
    if (params.sortBy) qs.set('sortBy', params.sortBy);
    return requestJson<StockSnapshot[]>(`/api/market/screener?${qs.toString()}`);
  },

  getCorporateActions: () => requestJson<CorporateAction[]>('/api/market/corporate-actions'),

  applyCorporateAction: (actionId: number) =>
    requestJson<CorporateAction>(`/api/market/corporate-actions/${actionId}/apply`, { method: 'POST' }),

  searchStocks: (query: string) =>
    requestJson<StockSearchResult[]>(`/api/market/search?q=${encodeURIComponent(query)}`),

  trackStock: (symbol: string) =>
    requestJson<StockSnapshot>('/api/market/track', {
      method: 'POST',
      body: JSON.stringify({ symbol }),
    }),

  getStockDetail: (symbol: string, range: ChartRange = '1D') =>
    requestJson<{ stock: StockSnapshot; range: string; history: PriceTick[] }>(
      `/api/market/stocks/${encodeURIComponent(symbol)}?range=${encodeURIComponent(range)}`
    ),

  getStockInsights: (symbol: string, includeAi = true, userId = 0) =>
    requestJson<StockInsightsResponse>(
      `/api/market/insights/${encodeURIComponent(symbol)}?ai=${includeAi}&userId=${userId}`
    ),

  controlMarket: (body: {
    running?: boolean;
    feedMode?: MarketFeedMode;
    tickIntervalMs?: number;
    volatilityMultiplier?: number;
    action?: 'NEWS_SHOCK' | 'STEP_TICK' | 'REFRESH_LIVE';
    symbol?: string;
  }) =>
    requestJson<MarketSnapshotPayload>('/api/market/control', {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  // Authentication, Security & Wallet
  requestOtp: (
    targetPhone: string,
    purpose: 'REGISTER' | 'WITHDRAW' | 'FORGOT_PASSWORD' | 'GENERAL',
    userId?: number,
    username?: string
  ) =>
    requestJson<OtpIssueResult>('/api/auth/otp', {
      method: 'POST',
      body: JSON.stringify({ targetPhone, purpose, ...(userId ? { userId } : {}), ...(username ? { username } : {}) }),
    }),

  getUsers: () => requestJson<UserAccountSnapshot[]>('/api/users'),

  createUser: async (payload: {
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
  }) => {
    const res = await requestJson<UserAccountSnapshot>('/api/users', {
      method: 'POST',
      body: JSON.stringify(payload),
    });
    if (res.token) setAuthToken(res.token);
    return res;
  },

  loginUser: async (username: string, password: string) => {
    const res = await requestJson<UserAccountSnapshot>('/api/users/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    });
    if (res.token) setAuthToken(res.token);
    return res;
  },

  forgotPassword: (payload: { username: string; otpChallengeId: string; otpCode: string; newPassword: string }) =>
    requestJson<UserAccountSnapshot>('/api/users/forgot-password', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  changePassword: async (userId: number, currentPassword: string, newPassword: string) => {
    const res = await requestJson<UserAccountSnapshot>(`/api/users/${userId}/change-password`, {
      method: 'POST',
      body: JSON.stringify({ currentPassword, newPassword }),
    });
    if (res.token) setAuthToken(res.token);
    return res;
  },

  logoutAllDevices: (userId: number) =>
    requestJson<{ revokedSessions: number }>(`/api/users/${userId}/logout-all`, {
      method: 'POST',
    }),

  exportPersonalData: (userId: number) =>
    triggerAuthenticatedDownload(`/api/users/${userId}/export-data`, `apexgroww-dpdp-export-${userId}.json`),

  deleteAccount: async (userId: number, password: string) => {
    const res = await requestJson<{ deleted: boolean }>(`/api/users/${userId}`, {
      method: 'DELETE',
      body: JSON.stringify({ password }),
    });
    setAuthToken(null);
    return res;
  },

  getAlertNotifications: (userId: number, limit = 30) =>
    requestJson<AlertNotification[]>(`/api/users/${userId}/notifications?limit=${limit}`),

  subscribePush: (userId: number, endpoint: string) =>
    requestJson<{ subscribed: boolean }>(`/api/users/${userId}/push-subscribe`, {
      method: 'POST',
      body: JSON.stringify({ endpoint }),
    }),

  getHolidays: () => requestJson<NseHoliday[]>('/api/market/holidays'),

  // Admin Console (RBAC Protected)
  activateAdmin: (userId: number, inviteCode: string) =>
    requestJson<UserAccountSnapshot>('/api/admin/activate', {
      method: 'POST',
      body: JSON.stringify({ userId, inviteCode }),
    }),

  getAdminOverview: () => requestJson<AdminOverview>('/api/admin/overview'),

  adminUnlockUser: (targetUserId: number) =>
    requestJson<UserAccountSnapshot>(`/api/admin/users/${targetUserId}/unlock`, { method: 'POST' }),

  adminCreateCorporateAction: (payload: {
    symbol: string;
    actionType: 'DIVIDEND' | 'SPLIT' | 'BONUS';
    ratioOrAmount: number;
    exDate: string;
    description: string;
  }) =>
    requestJson<CorporateAction>('/api/admin/corporate-actions', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  adminImportCorporateActionsCsv: (csvContent: string) =>
    requestJson<CorporateAction[]>('/api/admin/corporate-actions', {
      method: 'POST',
      body: JSON.stringify({ csvContent }),
    }),

  adminRunSchedulers: () =>
    requestJson<{ sipsExecuted: number; dayOrdersExpired: number; corporateActionsApplied: number; misSquaredOff: number }>(
      '/api/admin/schedulers/run',
      { method: 'POST' }
    ),

  adminSaveRules: (payload: Partial<MarketRulesConfig>) =>
    requestJson<MarketRulesConfig>('/api/admin/rules', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  adminUpsertHoliday: (holidayDate: string, description: string) =>
    requestJson<NseHoliday[]>('/api/admin/holidays', {
      method: 'POST',
      body: JSON.stringify({ holidayDate, description }),
    }),

  adminDeleteHoliday: (holidayDate: string) =>
    requestJson<NseHoliday[]>(`/api/admin/holidays/${encodeURIComponent(holidayDate)}`, { method: 'DELETE' }),

  logoutUser: async () => {
    try {
      await requestJson('/api/users/logout', { method: 'POST' });
    } finally {
      setAuthToken(null);
    }
  },

  depositCash: (userId: number, amount: number) =>
    requestJson<UserAccountSnapshot>(`/api/users/${userId}/deposit`, {
      method: 'POST',
      body: JSON.stringify({ amount }),
    }),

  withdrawCash: (userId: number, amount: number, otpChallengeId: string, otpCode: string) =>
    requestJson<UserAccountSnapshot>(`/api/users/${userId}/withdraw`, {
      method: 'POST',
      body: JSON.stringify({ amount, otpChallengeId, otpCode }),
    }),

  getSecurityAudit: (userId: number, limit = 40) =>
    requestJson<SecurityAuditEntry[]>(`/api/users/${userId}/audit?limit=${limit}`),

  // Portfolio, Tax P&L, Charges & Orders
  getPortfolio: (userId: number) => requestJson<PortfolioSummary>(`/api/portfolio/${userId}`),

  getPortfolioChart: (userId: number, range: ChartRange = '1M') =>
    requestJson<PortfolioHistoryPoint[]>(`/api/portfolio/${userId}/chart?range=${encodeURIComponent(range)}`),

  getTaxPnl: (userId: number, fy = 'CURRENT') =>
    requestJson<TaxPnlReport>(`/api/portfolio/${userId}/tax-pnl?fy=${encodeURIComponent(fy)}`),

  previewCharges: (payload: {
    side: OrderSide;
    productType: ProductType;
    symbol: string;
    price?: number | null;
    quantity: number;
  }) =>
    requestJson<ChargesBreakdown>('/api/orders/preview-charges', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  placeOrder: (payload: {
    userId: number;
    symbol: string;
    side: OrderSide;
    orderType: OrderType;
    productType?: ProductType;
    validity?: OrderValidity;
    quantity: number;
    limitPrice?: number | null;
  }) =>
    requestJson<TransactionRecord>('/api/orders', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  modifyOrder: (orderId: number, userId: number, quantity: number, limitPrice: number | null) =>
    requestJson<TransactionRecord>(`/api/orders/${orderId}`, {
      method: 'PUT',
      body: JSON.stringify({ userId, quantity, limitPrice }),
    }),

  cancelOrder: (orderId: number, userId: number) =>
    requestJson<TransactionRecord>(`/api/orders/${orderId}?userId=${userId}`, {
      method: 'DELETE',
    }),

  executeAmoOrders: (userId: number) =>
    requestJson<TransactionRecord[]>('/api/orders/execute-amo', {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),

  squareOffMis: () =>
    requestJson<TransactionRecord[]>('/api/orders/square-off-mis', {
      method: 'POST',
    }),

  getTransactions: (userId: number, symbol = 'ALL', status = 'ALL', limit = 150) =>
    requestJson<TransactionRecord[]>(
      `/api/transactions/${userId}?symbol=${encodeURIComponent(symbol)}&status=${encodeURIComponent(status)}&limit=${limit}`
    ),

  // Named Watchlists
  getWatchlists: (userId: number) => requestJson<WatchlistRecord[]>(`/api/watchlists/${userId}`),

  createWatchlist: (userId: number, name: string) =>
    requestJson<WatchlistRecord>('/api/watchlists', {
      method: 'POST',
      body: JSON.stringify({ userId, name }),
    }),

  deleteWatchlist: (watchlistId: number, userId: number) =>
    requestJson<WatchlistRecord[]>(`/api/watchlists/${watchlistId}?userId=${userId}`, {
      method: 'DELETE',
    }),

  addToWatchlist: (watchlistId: number, userId: number, symbol: string) =>
    requestJson<WatchlistRecord[]>(`/api/watchlists/${watchlistId}/items`, {
      method: 'POST',
      body: JSON.stringify({ userId, symbol }),
    }),

  removeFromWatchlist: (watchlistId: number, userId: number, symbol: string) =>
    requestJson<WatchlistRecord[]>(
      `/api/watchlists/${watchlistId}/items?userId=${userId}&symbol=${encodeURIComponent(symbol)}`,
      { method: 'DELETE' }
    ),

  // Price Alerts
  getPriceAlerts: (userId: number) => requestJson<PriceAlert[]>(`/api/alerts/${userId}`),

  createPriceAlert: (payload: {
    userId: number;
    symbol: string;
    conditionType: 'ABOVE' | 'BELOW' | 'PCT_CHANGE';
    targetValue: number;
  }) =>
    requestJson<PriceAlert>('/api/alerts', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  deletePriceAlert: (alertId: number, userId: number) =>
    requestJson<PriceAlert[]>(`/api/alerts/${alertId}?userId=${userId}`, {
      method: 'DELETE',
    }),

  // External Broker Portfolio ("Track Real Holdings Mode")
  getExternalHoldings: (userId: number) => requestJson<ExternalHolding[]>(`/api/external/${userId}`),

  addExternalHolding: (payload: {
    userId: number;
    symbol: string;
    brokerName: string;
    quantity: number;
    avgBuyPrice: number;
    buyDate: string;
  }) =>
    requestJson<ExternalHolding>('/api/external', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  importExternalCsv: (userId: number, csvContent: string, brokerName: string) =>
    requestJson<ExternalHolding[]>('/api/external/import-csv', {
      method: 'POST',
      body: JSON.stringify({ userId, csvContent, brokerName }),
    }),

  deleteExternalHolding: (holdingId: number, userId: number) =>
    requestJson<ExternalHolding[]>(`/api/external/${holdingId}?userId=${userId}`, {
      method: 'DELETE',
    }),

  // Mutual Funds, SIPs & Financial Goals
  getMfCatalog: () => requestJson<MutualFundInfo[]>('/api/mf/catalog'),

  searchMf: (query: string) =>
    requestJson<MutualFundInfo[]>(`/api/mf/search?q=${encodeURIComponent(query)}`),

  getMfPortfolio: (userId: number) =>
    requestJson<{ holdings: MutualFundHolding[]; sips: SipPlan[] }>(`/api/mf/portfolio/${userId}`),

  investMfLumpsum: (userId: number, schemeCode: string, amount: number) =>
    requestJson<MutualFundHolding>('/api/mf/invest', {
      method: 'POST',
      body: JSON.stringify({ userId, schemeCode, amount }),
    }),

  redeemMf: (userId: number, schemeCode: string, units: number) =>
    requestJson<MutualFundHolding[]>('/api/mf/redeem', {
      method: 'POST',
      body: JSON.stringify({ userId, schemeCode, units }),
    }),

  createSip: (payload: {
    userId: number;
    schemeCode: string;
    monthlyAmount: number;
    sipDay: number;
    executeFirstNow: boolean;
  }) =>
    requestJson<SipPlan>('/api/mf/sip', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  executeSip: (sipId: number, userId: number) =>
    requestJson<SipPlan>(`/api/mf/sip/${sipId}/execute`, {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),

  updateSipStatus: (sipId: number, userId: number, status: 'ACTIVE' | 'PAUSED' | 'CANCELLED') =>
    requestJson<SipPlan[]>(`/api/mf/sip/${sipId}/status`, {
      method: 'POST',
      body: JSON.stringify({ userId, status }),
    }),

  getGoals: (userId: number) => requestJson<FinancialGoal[]>(`/api/goals/${userId}`),

  createGoal: (payload: {
    userId: number;
    goalName: string;
    category: string;
    targetAmount: number;
    targetYears: number;
    expectedReturnPct: number;
    currentSaved: number;
  }) =>
    requestJson<FinancialGoal>('/api/goals', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  deleteGoal: (goalId: number, userId: number) =>
    requestJson<FinancialGoal[]>(`/api/goals/${goalId}?userId=${userId}`, {
      method: 'DELETE',
    }),

  // Gemini AI Advisor
  getAiStatus: () =>
    requestJson<{
      configured: boolean;
      activeModel?: string;
      rateLimitPerMinute?: number;
      educationalDisclaimer?: string;
    }>('/api/ai/status'),

  getPortfolioAi: (userId: number) => requestJson<PortfolioAiInsights>(`/api/ai/portfolio/${userId}`),

  getMfAi: (schemeCode: string) =>
    requestJson<MfAiInsights>(`/api/ai/mf/${encodeURIComponent(schemeCode)}`),

  askCopilot: (payload: { userId: number; symbol?: string; question: string }) =>
    requestJson<CopilotAnswer>('/api/ai/ask', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  importStocksCsv: (csvContent: string) =>
    requestJson<{ importedCount: number; stocks: StockSnapshot[] }>('/api/files/import-stocks', {
      method: 'POST',
      body: JSON.stringify({ csvContent }),
    }),

  downloadStatement: (params: {
    userId: number;
    format: 'pdf' | 'xlsx' | 'csv' | 'json';
    period: 'month' | 'year' | 'all';
    year?: number;
    month?: number;
  }) => {
    const qs = new URLSearchParams({
      userId: String(params.userId),
      format: params.format,
      period: params.period,
    });
    if (params.year) qs.set('year', String(params.year));
    if (params.month) qs.set('month', String(params.month));
    return triggerAuthenticatedDownload(`/api/files/statement?${qs.toString()}`, `statement.${params.format}`);
  },

  downloadContractNotePdf: (txId: number) =>
    triggerAuthenticatedDownload(`/api/files/contract-note/${txId}`, `contract-note-${txId}.pdf`),

  downloadTaxPnlPdf: (userId: number, fy = 'CURRENT') =>
    triggerAuthenticatedDownload(
      `/api/files/tax-pnl?userId=${userId}&fy=${encodeURIComponent(fy)}`,
      `tax-pnl-${userId}.pdf`
    ),
};

export type OrderSide = 'BUY' | 'SELL';
export type OrderType = 'MARKET' | 'LIMIT' | 'STOP_LOSS' | 'AMO';
export type ProductType = 'CNC' | 'MIS';
export type OrderValidity = 'DAY' | 'GTC';
export type OrderStatus = 'FILLED' | 'PENDING' | 'CANCELLED' | 'REJECTED';
export type MarketFeedMode = 'REAL_LIVE' | 'SIMULATED';
export type ChartRange = '1D' | '1W' | '1M' | '1Y' | '5Y';

export interface MarketSessionStatus {
  exchangeOpen: boolean;
  statusBadge: string;
  detailMessage: string;
  lastTradedAt: string;
  sessionStart: string | null;
  sessionEnd: string | null;
}

export interface StockFundamentals {
  peRatio: number;
  roePercent: number;
  dividendYieldPercent: number;
  eps: number;
  bookValue: number;
  debtToEquity: number;
}

export interface ChargesBreakdown {
  brokerage: number;
  stt: number;
  exchangeTxnFee: number;
  sebiFee: number;
  stampDuty: number;
  gst: number;
  dpCharge: number;
  totalCharges: number;
  grossAmount: number;
  netAmount: number;
}

export interface StockSnapshot {
  symbol: string;
  companyName: string;
  sector: string;
  currency: string;
  exchange: string;
  currentPrice: number;
  previousClose: number;
  dayOpen: number;
  dayHigh: number;
  dayLow: number;
  fiftyTwoWeekHigh: number;
  fiftyTwoWeekLow: number;
  changeAmount: number;
  changePercent: number;
  bidPrice: number;
  askPrice: number;
  volume: number;
  volatility: number;
  drift: number;
  marketCapBillions: number;
  updatedAt: string;
  sparkline: number[];
  fundamentals?: StockFundamentals;
}

export interface MarketIndexQuote {
  symbol: string;
  name: string;
  value: number;
  changeAmount: number;
  changePercent: number;
  updatedAt: string;
}

export interface StockSearchResult {
  symbol: string;
  shortName: string;
  longName: string;
  exchange: string;
  sector: string;
  trackedLocally: boolean;
}

export interface PriceTick {
  timestamp: string;
  open: number;
  high: number;
  low: number;
  close: number;
  volume: number;
}

export interface IndicatorSignal {
  name: string;
  value: string;
  action: string;
}

export interface TechnicalIndicators {
  symbol: string;
  rating: string;
  bullishCount: number;
  neutralCount: number;
  bearishCount: number;
  scorePercent: number;
  rsi14: number;
  rsiSignal: string;
  macd: number;
  macdSignalLine: number;
  macdSignal: string;
  pivotPoint: number;
  resistance1: number;
  resistance2: number;
  resistance3: number;
  support1: number;
  support2: number;
  support3: number;
  movingAverages: IndicatorSignal[];
  oscillators: IndicatorSignal[];
}

export interface CompanyNewsItem {
  title: string;
  source: string;
  publishedAt: string;
  link: string;
}

export interface StockAiInsights {
  aiPowered: boolean;
  modelUsed: string;
  summary: string;
  economicResults: string;
  corporateEvents: string;
  technicalOutlook: string;
  keyRisks: string;
  generatedAt: string;
}

export interface PortfolioAiInsights {
  aiPowered: boolean;
  modelUsed: string;
  healthRating: string;
  summary: string;
  diversificationNotes: string;
  actionSteps: string;
  generatedAt: string;
}

export interface MfAiInsights {
  aiPowered: boolean;
  modelUsed: string;
  verdict: string;
  summary: string;
  sipSuitability: string;
  riskAndExpenseNote: string;
  generatedAt: string;
}

export interface CopilotAnswer {
  aiPowered: boolean;
  modelUsed: string;
  headline: string;
  answer: string;
  keyBullets: string[];
  generatedAt: string;
}

export interface StockInsightsResponse {
  stock: StockSnapshot;
  technicals: TechnicalIndicators;
  news: CompanyNewsItem[];
  educationalDisclaimer?: string;
  aiInsights?: StockAiInsights;
}

export interface WatchlistRecord {
  id: number;
  userId: number;
  name: string;
  symbols: string[];
  createdAt: string;
}

export interface MutualFundInfo {
  schemeCode: string;
  schemeName: string;
  fundHouse: string;
  category: string;
  nav: number;
  navDate: string;
  return1Y: number;
  return3Y: number;
  return5Y: number;
  expenseRatio: number;
  riskLevel: string;
  minSipAmount: number;
  navHistory: { date: string; nav: number }[];
}

export interface MutualFundHolding {
  schemeCode: string;
  schemeName: string;
  category: string;
  units: number;
  avgNav: number;
  currentNav: number;
  investedAmount: number;
  currentValue: number;
  returnsAmount: number;
  returnsPercent: number;
}

export interface SipPlan {
  id: number;
  userId: number;
  schemeCode: string;
  schemeName: string;
  monthlyAmount: number;
  sipDay: number;
  installmentsPaid: number;
  status: string;
  nextRunDate: string;
  createdAt: string;
}

export interface FinancialGoal {
  id: number;
  userId: number;
  goalName: string;
  category: string;
  targetAmount: number;
  targetYears: number;
  expectedReturnPct: number;
  monthlySipContribution: number;
  currentSaved: number;
  createdAt: string;
}

export interface PortfolioHistoryPoint {
  timestamp: string;
  label: string;
  investedValue: number;
  currentValue: number;
  returnsValue: number;
  returnsPercent: number;
}

export interface MarketNewsEvent {
  id: number;
  headline: string;
  sector: string;
  symbol: string;
  impactPercent: number;
  timestamp: string;
}

export interface MarketSnapshotPayload {
  running: boolean;
  feedMode: MarketFeedMode;
  sessionStatus?: MarketSessionStatus;
  tickIntervalMs: number;
  volatilityMultiplier: number;
  tickCount: number;
  timestamp: string;
  indices: MarketIndexQuote[];
  stocks: StockSnapshot[];
  recentNews: MarketNewsEvent[];
  latestNews?: MarketNewsEvent;
}

export interface DataProviderHealth {
  activeProvider: string;
  dataDelaySeconds: number;
  stale: boolean;
  consecutiveFailures: number;
  lastFreshAt: string;
}

export interface SectorPerformance {
  sector: string;
  stockCount: number;
  avgChangePercent: number;
  advancers: number;
  decliners: number;
  topSymbol: string;
}

export interface MarketOverview {
  topGainers: StockSnapshot[];
  topLosers: StockSnapshot[];
  near52WeekHighs: StockSnapshot[];
  near52WeekLows: StockSnapshot[];
  sectorHeatmap: SectorPerformance[];
  dataHealth?: DataProviderHealth;
}

export interface CorporateAction {
  id: number;
  symbol: string;
  actionType: string;
  ratioOrAmount: number;
  exDate: string;
  description: string;
  applied: boolean;
}

export interface PriceAlert {
  id: number;
  userId: number;
  symbol: string;
  conditionType: 'ABOVE' | 'BELOW' | 'PCT_CHANGE';
  targetValue: number;
  status: 'ACTIVE' | 'TRIGGERED';
  triggeredPrice: number | null;
  createdAt: string;
  triggeredAt: string | null;
}

export interface ExternalHolding {
  id: number;
  userId: number;
  symbol: string;
  brokerName: string;
  quantity: number;
  avgBuyPrice: number;
  buyDate: string;
  currentPrice: number;
  marketValue: number;
  investedValue: number;
  unrealizedPnl: number;
  unrealizedPnlPercent: number;
  createdAt: string;
}

export interface TaxMatchEntry {
  symbol: string;
  quantity: number;
  buyDate: string;
  sellDate: string;
  holdingDays: number;
  category: string;
  buyValueWithCharges: number;
  sellValueNetOfCharges: number;
  gainOrLoss: number;
}

export interface TaxPnlReport {
  userId: number;
  financialYear: string;
  stcgProfit: number;
  ltcgProfit: number;
  mfStcgProfit?: number;
  mfLtcgProfit?: number;
  intradaySpeculativePnl: number;
  totalChargesPaid: number;
  dividendIncome: number;
  estimatedStcgTax: number;
  estimatedLtcgTax: number;
  estimatedMfTax?: number;
  xirrPercent: number;
  benchmarkNiftyPercent: number;
  alphaPercent: number;
  entries: TaxMatchEntry[];
  mfEntries?: TaxMatchEntry[];
}

export interface SecurityAuditEntry {
  id: number;
  userId: number | null;
  eventType: string;
  details: string;
  createdAt: string;
}

export interface OtpIssueResult {
  challengeId: string;
  maskedTarget: string;
  sandboxHint: string;
  expiresInSeconds: number;
}

export interface AlertNotification {
  id: number;
  userId: number;
  channel: string;
  recipient: string;
  symbol: string;
  subject: string;
  message: string;
  status: string;
  createdAt: string;
}

export interface NseHoliday {
  holidayDate: string;
  description: string;
}

export interface MarketRulesConfig {
  id: number;
  effectiveFrom: string;
  cncBrokerageRate: number;
  misBrokerageRate: number;
  misBrokerageCap: number;
  sttDeliveryRate: number;
  sttIntradaySellRate: number;
  exchangeTxnNseRate: number;
  exchangeTxnBseRate: number;
  sebiTurnoverRate: number;
  stampDutyCncBuyRate: number;
  stampDutyMisBuyRate: number;
  gstRate: number;
  dpChargeCncSell: number;
  stcgTaxRate: number;
  ltcgTaxRate: number;
  ltcgExemption: number;
  circuitLimitPct: number;
  tickSize: number;
}

export interface AdminOverview {
  users: UserAccountSnapshot[];
  rulesHistory: MarketRulesConfig[];
  holidays: NseHoliday[];
  corporateActions: CorporateAction[];
  auditLog: SecurityAuditEntry[];
  offlineNotifications: AlertNotification[];
}

export interface UserAccountSnapshot {
  id: number;
  username: string;
  displayName: string;
  panNumber: string;
  phone: string;
  email?: string;
  dematId: string;
  role?: 'USER' | 'ADMIN';
  mustChangePassword?: boolean;
  consentGiven?: boolean;
  cashBalance: number;
  reservedCash?: number;
  availableCashBalance?: number;
  createdAt: string;
  token?: string;
}

export interface PortfolioPosition {
  symbol: string;
  companyName: string;
  sector: string;
  quantity: number;
  reservedQuantity?: number;
  availableQuantity?: number;
  averageCostBasis: number;
  currentPrice: number;
  marketValue: number;
  totalCost: number;
  unrealizedPnl: number;
  unrealizedPnlPercent: number;
  dayChangeValue: number;
}

export interface TransactionRecord {
  id: number;
  userId: number;
  username: string;
  symbol: string;
  side: OrderSide;
  orderType: OrderType;
  productType?: ProductType;
  validity?: OrderValidity;
  quantity: number;
  limitPrice: number | null;
  executedPrice: number | null;
  totalAmount: number;
  realizedPnl: number;
  charges?: ChargesBreakdown;
  netAmount?: number;
  reservedAmount?: number;
  status: OrderStatus;
  threadName: string;
  note: string;
  timestamp: string;
}

export interface PortfolioSummary {
  user: UserAccountSnapshot;
  cashBalance: number;
  reservedCash?: number;
  availableCashBalance?: number;
  investedValue: number;
  totalEquity: number;
  totalCostBasis: number;
  totalUnrealizedPnl: number;
  totalUnrealizedPnlPercent: number;
  totalRealizedPnl: number;
  dayChangeValue: number;
  dayChangePercent: number;
  xirrPercent?: number;
  benchmarkNiftyPercent?: number;
  alphaPercent?: number;
  totalChargesPaid?: number;
  positions: PortfolioPosition[];
  pendingOrders: TransactionRecord[];
}

export interface ApiErrorPayload {
  status: number;
  errorCode: string;
  message: string;
  timestamp?: string;
}

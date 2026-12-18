export type RiskClass = 'LOW' | 'MODERATE' | 'HIGH' | 'VERY_HIGH';
export type Severity = 'INFO' | 'WARNING' | 'CRITICAL';
export type InsightStatus = 'ACTIVE' | 'DISMISSED' | 'RESOLVED' | 'EXPIRED';
export type InsightSource = 'RULE_BASED' | 'NEURAL_NETWORK';

export const CATEGORIES = ['CONCENTRATION', 'PRICE_MOVEMENT', 'PERFORMANCE', 'VOLUME', 'DIVERSIFICATION', 'CASH', 'TRADING_ACTIVITY', 'RISK_MODEL', 'ANOMALY'] as const;

export interface Factor { name: string; score: number | null; weight: number; detail: string }
export interface HoldingView {
  symbol: string; sector: string; quantity: number; value: number; weight: number;
  dailyChangePercent: number | null; returnSinceCostPercent: number | null; periodReturnPercent: number | null;
}
export interface SectorView { sector: string; value: number; weight: number }
export interface Scores {
  healthScore: number | null; diversificationScore: number | null; riskScore: number | null; riskClass: RiskClass | null;
  healthFactors: Factor[]; diversificationFactors: Factor[]; riskFactors: Factor[]; formula: string;
}
export interface Analytics {
  computedAt: string; empty: boolean; totalValue: number; cash: number; investedValue: number; cashWeight: number;
  holdings: HoldingView[]; sectors: SectorView[];
  maxHoldingWeight: number | null; maxSectorWeight: number | null; hhi: number | null;
  volatility: number | null; maxDrawdown: number | null; sharpeRatio: number | null; averageCorrelation: number | null;
  portfolioReturn: number | null; benchmarkReturn: number | null; benchmarkSymbol: string | null; recentReturn: number | null;
  performanceBasis: string | null;
  correlation: { symbols: string[]; matrix: (number | null)[][] } | null;
  performance: { dates: string[]; portfolio: number[]; benchmark: number[]; benchmarkSymbol: string | null; basis: string | null } | null;
  scores: Scores;
  unavailable: Record<string, string>;
  quality: { holdingsWithHistory: number; holdingCount: number; observations: number; notes: string[] };
}

export interface NeuralRisk {
  riskClass: RiskClass; classScores: number[]; classLabels: string[]; normalizedInputs: number[];
  layerActivations: number[][]; featureSensitivity: Record<string, number>; modelVersion: string; inferredAt: string;
}
export interface NeuralAnomaly {
  reconstructionError: number; threshold: number; anomalyScore: number; anomalous: boolean; modelVersion: string; inferredAt: string;
}
export interface NeuralView {
  riskModelAvailable: boolean; anomalyModelAvailable: boolean; risk: NeuralRisk | null; anomaly: NeuralAnomaly | null;
  riskInputs: Record<string, number | null>; anomalyInputs: Record<string, number | null>; missingInputs: string[];
  ruleRiskClass: RiskClass | null; agreesWithRules: boolean | null; note: string | null; disclosure: string | null;
}
export interface ModelInfo {
  riskAvailable: boolean; anomalyAvailable: boolean; riskModelVersion: string | null; anomalyModelVersion: string | null;
  trainedAt: string | null; seed: number | null; riskArchitecture: number[]; anomalyArchitecture: number[];
  trainSize: number | null; validationSize: number | null; testSize: number | null;
  testAccuracy: number | null; baselineAccuracy: number | null; confusionMatrix: number[][];
  riskFeatureNames: string[]; anomalyFeatureNames: string[]; trainingDataDisclosure: string | null; limitations: string | null;
}

export type RuleStatus = { status: 'TRIGGERED' | 'CLEAR' | 'UNAVAILABLE'; reason?: string };
export interface InsightCounts { active: number; unread: number; critical: number; warning: number; info: number }
export interface Overview {
  computedAt: string; analytics: Analytics; neural: NeuralView; rules: Record<string, RuleStatus>; insightCounts: InsightCounts;
}

export interface InsightView {
  id: number | string; ruleKey: string; category: string; severity: Severity; source: InsightSource;
  title: string; message: string; recommendation: string | null; metric: number | null; threshold: number | null;
  evidence: Record<string, unknown> | null; status: InsightStatus; read: boolean;
  createdAt: string; updatedAt: string; expiresAt: string | null;
}
export interface FeedQuery { category?: string; severity?: string; status?: InsightStatus | 'ALL' }

export interface Scenario { id: string; name: string; description: string }
export interface SimRequest {
  marketShockPercent?: number;
  sectorShocks?: { sector: string; percent: number }[];
  stockShocks?: { symbol: string; percent: number }[];
  additions?: { symbol: string; amount: number }[];
  reductions?: { symbol: string; percent: number }[];
  scenario?: string;
}
export interface SimState {
  totalValue: number; investedValue: number; cash: number; unrealizedPnl: number; unrealizedPnlPercent: number | null;
  diversificationScore: number | null; healthScore: number | null; riskScore: number | null;
  ruleRiskClass: string | null; neuralRiskClass: string | null;
  maxHoldingWeight: number | null; maxSectorWeight: number | null; hhi: number | null; volatility: number | null; averageCorrelation: number | null;
  holdings: { symbol: string; sector: string; quantity: number; price: number; value: number; weight: number }[];
  sectors: SectorView[];
}
export interface SimResponse {
  scenario: string | null; before: SimState; after: SimState; changes: Record<string, number | null>;
  assumptions: string[]; warnings: string[]; unavailable: Record<string, string>;
}

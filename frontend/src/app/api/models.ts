/** Types of the backend REST API (/api/v1). */

/** Limits of a session; every limit is optional. */
export interface Budget {
  maxAttempts: number | null;
  maxCost: number | null;
  maxSimulatedMs: number | null;
}

/** A policy preset (from /policies). */
export interface PolicyInfo {
  id: string;
  family: string;
  version: string;
  description: string;
  usesValueEstimates: boolean;
  parameters: Record<string, unknown>;
  budget: Budget | null;
  key: string;
}

/** The complete policy configuration a session runs with. */
export interface SessionPolicy {
  presetId: string | null;
  family: string;
  version: string;
  parameters: Record<string, unknown>;
  budget: Budget | null;
  key: string;
}

/** Characteristics of a provider in one scenario. */
export interface ProviderCharacteristics {
  id: string;
  description: string;
  cost: number;
  latencyMs: number;
  latencyJitterMs: number;
  timeoutMs: number | null;
  available: boolean;
  failureRate: number;
  timeoutProbability: number;
  expectedLatencyMs: number;
  successProbability: number;
}

/** A provider with the features it supplies (from /providers and /scenarios). */
export interface ProviderInfo extends ProviderCharacteristics {
  suppliedFeatures: string[];
}

export interface ScenarioInfo {
  id: string;
  displayName: string;
  description: string | null;
  kind: 'PRESET' | 'CUSTOM';
  seed: number;
  isDefault: boolean;
  createdAt: string;
  archivedAt: string | null;
  providers: ProviderInfo[];
}

export interface ScenariosResponse {
  defaultScenario: string;
  scenarios: ScenarioInfo[];
}

export interface DecisionCandidate {
  providerId: string;
  status: 'FEASIBLE' | 'ACQUIRED' | 'FAILED_EARLIER' | 'UNAVAILABLE' | 'OVER_BUDGET';
  cost: number;
  latencyMs: number;
  latencyJitterMs: number;
  timeoutMs: number | null;
  failureRate: number;
  timeoutProbability: number;
  successProbability: number;
  expectedLatencyMs: number;
  expectedInformationGainBits: number | null;
  expectedProbability: number | null;
  expectedAbsoluteChange: number | null;
  price: number | null;
  score: number | null;
  selected: boolean;
}

export interface DecisionDetails {
  policyId: string;
  policyVersion: string;
  parameters: Record<string, unknown>;
  action: 'ACQUIRE' | 'STOP';
  budget?: Budget | null;
  estimation: {
    method: string;
    sampleSize: number;
    referenceVersion: string;
    modelVersion: string;
    currentProbability: number;
  } | null;
  candidates: DecisionCandidate[];
}

export interface PredictionView {
  sequenceNumber: number;
  probability: number;
  observedMask: string[];
  modelVersion: string;
  createdAt: string;
}

export interface StepView {
  stepNumber: number;
  providerId: string;
  status: 'SUCCESS' | 'FAILED';
  decisionReason: string;
  failureType: 'FAILURE' | 'TIMEOUT' | null;
  failureReason: string | null;
  acquiredFeatures: Record<string, number> | null;
  chargedCost: number;
  simulatedLatencyMs: number;
  predictionSequenceNumber: number | null;
  decisionDetails: DecisionDetails | null;
}

export interface Session {
  sessionId: string;
  recordId: string;
  status: 'ACTIVE' | 'COMPLETED' | 'FAILED';
  policyId: string;
  datasetSplit: string;
  scenarioVersion: string;
  providers: ProviderCharacteristics[];
  featureConfigVersion: string;
  modelVersion: string;
  observedFeatures: Record<string, number>;
  observedMask: string[];
  acquiredProviders: string[];
  remainingProviders: string[];
  latestPrediction: PredictionView;
  predictions: PredictionView[];
  steps: StepView[];
  totalCost: number;
  accumulatedSimulatedMs: number;
  executionMs: number;
  stopReason: string | null;
  stopExplanation: string | null;
  stopDecision: DecisionDetails | null;
  createdAt: string;
  policy: SessionPolicy;
}

export interface AdvanceResponse {
  outcome: 'ACQUIRED' | 'PROVIDER_FAILED' | 'STOPPED';
  decisionReason: string;
  decision: DecisionDetails | null;
  step: StepView | null;
  session: Session;
}

export interface CreateSessionRequest {
  recordId: string;
  policyId: string;
  scenarioId?: string;
}

/** A record of the served split with its initial information only (from /records). */
export interface RecordView {
  recordId: string;
  initialFeatures: Record<string, number>;
}

export interface RecordsResponse {
  split: string;
  page: number;
  size: number;
  total: number;
  records: RecordView[];
}

/** A stored session in the list of sessions (from /sessions). */
export interface SessionSummary {
  id: string;
  recordId: string;
  policyId: string;
  policyKey: string | null;
  scenarioVersion: string;
  status: 'ACTIVE' | 'COMPLETED' | 'FAILED';
  stopReason: string | null;
  initialProbability: number;
  latestProbability: number;
  steps: number;
  acquiredProviders: number;
  totalCost: number;
  accumulatedSimulatedMs: number;
  createdAt: string;
  updatedAt: string;
}

export interface SessionListResponse {
  page: number;
  size: number;
  total: number;
  sessions: SessionSummary[];
}

/** What the backend serves (from /system): the data split, the record count and the versions in use. */
export interface SystemInfo {
  split: 'validation' | 'test';
  records: number;
  featureConfigVersion: string;
  modelService: {
    available: boolean;
    modelVersion: string | null;
    featureConfigVersion: string | null;
    valueReferenceVersion: string | null;
  };
}

/** An experiment run as listed by /experiments (configuration and progress; results are separate). */
export interface ExperimentRunInfo {
  id: string;
  name: string;
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
  datasetSplit: string;
  accessMode: string;
  recordSelection: { mode: string; sampleSize: number | null; seed: number | null };
  recordCount: number;
  replicates: number;
  /** Complete policy configurations; results refer to them by index. */
  policies: RunPolicy[];
  /** Scenario snapshots taken when the run was created; results refer to them by index. */
  scenarios: { index: number; scenario: { version: string; description: string | null; seed: number } }[];
  featureConfigVersion: string;
  modelVersion: string | null;
  referenceVersion: string | null;
  codeVersion: string;
  configHash: string;
  totalUnits: number;
  doneUnits: number;
  failedUnits: number;
  progress: number;
  error: string | null;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  evaluated: boolean;
  /** OK, ERROR (could not or should not be evaluated), or null if not evaluated yet. */
  evaluationStatus: 'OK' | 'ERROR' | null;
  evaluationNote: string | null;
}

export interface RunPolicy {
  index: number;
  presetId: string | null;
  family: string;
  version: string;
  parameters: Record<string, unknown>;
  budget: Budget | null;
  key: string;
}

/** Operational aggregates of one configuration in one scenario (from /experiments/{id}/summary). */
export interface RunSummaryGroup {
  policyIndex: number;
  policyKey: string;
  scenarioIndex: number;
  scenarioId: string;
  summary: {
    units: number;
    errors: number;
    records: number;
    replicates: number;
    cost: { mean: number; median: number; p95: number };
    simulatedMs: { mean: number; median: number; p95: number };
    attemptsMean: number;
    acquisitionsMean: number;
    failuresMean: number;
    timeoutsMean: number;
    /** Share of units per stop reason. */
    stopReasons: Record<string, number>;
    /** Mean calls attempted and values acquired per provider and unit. */
    providers: Record<string, { attempted: number; acquired: number }>;
  };
}

export interface RunSummary {
  experimentId: string;
  status: ExperimentRunInfo['status'];
  doneUnits: number;
  totalUnits: number;
  groups: RunSummaryGroup[];
}

/** A metric with its 95% interval, as stored by the offline evaluator. */
export interface MetricInterval {
  value: number;
  low: number;
  high: number;
  replicateSd: number;
}

/** A paired difference from the reference configuration with its 95% interval. */
export interface MetricDifference {
  difference: number;
  low: number;
  high: number;
}

export type MetricName =
  | 'rocAuc'
  | 'prAuc'
  | 'logLoss'
  | 'brier'
  | 'cost'
  | 'simulatedMs'
  | 'attempts'
  | 'acquisitions'
  | 'failures'
  | 'timeouts';

/** The evaluator's stored evaluation of a run: aggregates only, never per-record values. */
export interface RunEvaluation {
  experimentId: string;
  status: 'OK' | 'ERROR';
  evaluatedAt: string;
  error: string | null;
  evaluation?: {
    records: number;
    complete: boolean;
    evaluatorVersion: string;
    bootstrap: { seed: number; samples: number };
    conventions: Record<string, string>;
    groups: {
      policyIndex: number;
      scenarioIndex: number;
      policyKey: string;
      scenarioId: string;
      replicates: number;
      metrics: Partial<Record<MetricName, MetricInterval>>;
    }[];
    comparisons: {
      policyIndex: number;
      scenarioIndex: number;
      referencePolicyIndex: number;
      scenarioId: string;
      differences: Partial<Record<MetricName, MetricDifference>>;
    }[];
    equivalentBehavior: { scenarioIndex: number; scenarioId: string; policyIndices: number[] }[];
  };
}

/** One unit of a run: one account under one configuration, scenario and replicate (no values, no labels). */
export interface UnitResult {
  policyIndex: number;
  scenarioIndex: number;
  recordId: string;
  replicate: number;
  status: 'OK' | 'ERROR';
  initialProbability: number | null;
  finalProbability: number | null;
  totalCost: number;
  simulatedMs: number;
  attempts: number;
  acquisitions: number;
  stopReason: string | null;
  steps: { providerId: string; outcome: 'SUCCESS' | 'FAILURE' | 'TIMEOUT'; probabilityAfter: number | null }[];
  error: string | null;
}

/** One provider's settings in a new custom scenario. */
export interface ProviderSettingsInput {
  cost: number;
  latencyMs: number;
  latencyJitterMs: number;
  timeoutMs: number | null;
  failureRate: number;
  available: boolean;
}

export interface CreateScenarioRequest {
  displayName: string;
  description: string | null;
  seed: number;
  providers: Record<string, ProviderSettingsInput>;
}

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
  recordCount: number;
  replicates: number;
  policies: { index: number; presetId: string | null; key: string }[];
  scenarios: { index: number; scenario: { version: string } }[];
  totalUnits: number;
  doneUnits: number;
  failedUnits: number;
  progress: number;
  createdAt: string;
  finishedAt: string | null;
  evaluated: boolean;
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

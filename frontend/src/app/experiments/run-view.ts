import {
  ExperimentRunInfo,
  MetricDifference,
  MetricInterval,
  MetricName,
  RunEvaluation,
  RunPolicy,
  RunSummaryGroup,
} from '../api/models';
import { strategyLabel } from '../shared/labels';

/**
 * The eight runs of the validation study (decision 005), with their configuration hashes, exactly as recorded
 * in experiments/validation/study.json. The study is one predefined study split into eight runs for computing
 * reasons; a stored run belongs to it only if both its ID and its configuration hash match. Every value shown
 * comes from the evaluations stored with these runs.
 */
export const STUDY_RUNS: { id: string; configHash: string }[] = [
  {
    id: 'e1c84fd9-1555-4303-bc0c-bec29a076f2f',
    configHash: '02ddf853abe97f0984516aeb964ea2bb45babdcd015feb3b3050d68b72eb40b8',
  },
  {
    id: '8b33715f-2ff2-4da7-a420-82c929dd2700',
    configHash: '19890326c02021dba8f31ad1a322cf78c035ea2089d70ba8081b6d1f6def0f55',
  },
  {
    id: 'bc9595f4-168f-4edc-b962-0c828a099f6a',
    configHash: 'c8bd58684393aae733824c3a2ad584a113b0c21f90fc5255a944bac5823f5182',
  },
  {
    id: 'b552f17d-bf12-4d80-8520-b36279b44f1c',
    configHash: '9f1124ebf1060911bb9a835af0dc3ffe36c3a6d93670ad8fe05a8355673e771a',
  },
  {
    id: 'a5c342cf-abad-4f9b-a5f1-632b32474823',
    configHash: '61faffd5aebf26281abd1f2cbacaa2357b075c412cbea46f74a7db33d3e84b48',
  },
  {
    id: 'd4b07cac-e962-4b2f-a61f-b2bf13c9139b',
    configHash: '9b13b87f689a829a524c472d0a8d8991e37721c8262fb7174e0109e647eb4fa1',
  },
  {
    id: '9a31c4db-0263-42e0-9a88-ce843543f65e',
    configHash: 'afade9e63f78ec41511758a99b6fd4fbe133f537d1e6ae0fae5706b6cbc3de53',
  },
  {
    id: '0525763b-fa55-435c-b014-ecbbcf82ca42',
    configHash: '429f5baa59a1daed3044d7900dc62b6b4dfb864cbd355274384e11b94ffdcf10',
  },
];

export const STUDY_RUN_IDS = STUDY_RUNS.map((r) => r.id);

/** True if a stored run is one of the study's runs, with the recorded configuration. */
export function isStudyRun(run: { id: string; configHash: string }): boolean {
  return STUDY_RUNS.some((r) => r.id === run.id && r.configHash === run.configHash);
}

/**
 * Every configuration of a run in one scenario, key configurations first, joined from the run's stored
 * evaluation (metrics and paired differences from full acquisition) and operational summary.
 */
export function buildRows(
  run: ExperimentRunInfo,
  scenarioIndex: number,
  evaluation: RunEvaluation['evaluation'] | null,
  summaryGroups: RunSummaryGroup[],
): ConfigRow[] {
  const s = scenarioIndex;
  const groups = new Map(
    (evaluation?.groups ?? []).filter((g) => g.scenarioIndex === s).map((g) => [g.policyIndex, g]),
  );
  const comparisons = (evaluation?.comparisons ?? []).filter((c) => c.scenarioIndex === s);
  const reference = comparisons[0]?.referencePolicyIndex ?? null;
  const referenceIsFull = reference !== null && keyRole(run.policies[reference]) === 'full';
  const diffs = new Map(comparisons.map((c) => [c.policyIndex, c.differences]));
  const ops = new Map(
    summaryGroups.filter((g) => g.scenarioIndex === s).map((g) => [g.policyIndex, g.summary]),
  );
  const same = (evaluation?.equivalentBehavior ?? []).filter((g) => g.scenarioIndex === s);
  return [...run.policies]
    .sort((a, b) => roleRank(a) - roleRank(b))
    .map((p) => {
      const role = keyRole(p);
      const diff = diffs.get(p.index) ?? null;
      const group = same.find((g) => g.policyIndices.includes(p.index));
      return {
        policy: p,
        label: role ? KEY_ROLES[role].label : configLabel(p),
        role,
        quality: groups.get(p.index)?.metrics ?? null,
        diff,
        criterion: diff && referenceIsFull ? qualityCriterion(diff) : null,
        ops: ops.get(p.index) ?? null,
        isReference: p.index === reference,
        sameAs: (group?.policyIndices ?? [])
          .filter((i) => i !== p.index)
          .map((i) => configLabel(run.policies[i])),
      };
    });
}

/** A signed number with a true minus sign, e.g. "+0.0021" or "−0.0084"; zero after rounding is "±0.0000". */
export function signed(value: number, digits: number): string {
  const text = Math.abs(value).toFixed(digits);
  return `${Number(text) === 0 ? '±' : value > 0 ? '+' : '−'}${text}`;
}

/** "−53%": the relative change of a value against a reference. */
export function change(value: number, reference: number): string {
  if (reference === 0) {
    return '';
  }
  const pct = Math.round(((value - reference) / reference) * 100);
  return `${pct > 0 ? '+' : pct < 0 ? '−' : ''}${Math.abs(pct)}%`;
}

/** The configurations of the study's primary comparisons (decision 005), in the order they are shown. */
export type KeyRole = 'selected' | 'full' | 'repayment' | 'threshold';

export const KEY_ROLES: Record<KeyRole, { label: string }> = {
  selected: { label: 'Selected adaptive' },
  full: { label: 'Full acquisition' },
  repayment: { label: 'Repayment first' },
  threshold: { label: 'Uncertainty threshold 0.65' },
};

const ROLE_ORDER: KeyRole[] = ['selected', 'full', 'repayment', 'threshold'];

function num(value: unknown): number | null {
  return typeof value === 'number' ? value : null;
}

function noBudget(p: RunPolicy): boolean {
  return p.budget === null;
}

/** One configuration in the selected scenario of a run, with everything the run page shows about it. */
export interface ConfigRow {
  policy: RunPolicy;
  label: string;
  role: KeyRole | null;
  quality: Partial<Record<MetricName, MetricInterval>> | null;
  /** Paired differences from the reference (full acquisition), as stored by the evaluator. */
  diff: Partial<Record<MetricName, MetricDifference>> | null;
  criterion: { met: boolean; rocAucLow: number; logLossHigh: number } | null;
  ops: RunSummaryGroup['summary'] | null;
  isReference: boolean;
  sameAs: string[];
}

/** Which key configuration of the study a policy is, if any. */
export function keyRole(p: RunPolicy): KeyRole | null {
  if (p.family === 'ADAPTIVE' && noBudget(p)) {
    const params = p.parameters;
    if (
      num(params['costWeightBitsPerUnit']) === 0.005 &&
      num(params['latencyWeightBitsPerSecond']) === 0.005 &&
      num(params['sampleSize']) === 200
    ) {
      return 'selected';
    }
  }
  if (p.family === 'FULL_ACQUISITION' && noBudget(p)) {
    return 'full';
  }
  if (p.presetId === 'REPAYMENT_FIRST') {
    return 'repayment';
  }
  if (
    p.family === 'SIMPLE_THRESHOLD' &&
    noBudget(p) &&
    num(p.parameters['entropyThresholdBits']) === 0.65
  ) {
    return 'threshold';
  }
  return null;
}

/** Sort key: the key configurations first, in their fixed order, then the others in the run's order. */
export function roleRank(p: RunPolicy): number {
  const role = keyRole(p);
  return role === null ? ROLE_ORDER.length + p.index : ROLE_ORDER.indexOf(role);
}

/**
 * A parameter sweep whose points may be joined by a line: the adaptive cost weights (same K and time weight,
 * no budget) or the simple-threshold values of h (no budget). Other configurations are separate points.
 */
export function sweep(p: RunPolicy): { id: string; label: string; order: number } | null {
  if (!noBudget(p)) {
    return null;
  }
  if (p.family === 'ADAPTIVE') {
    const k = num(p.parameters['sampleSize']);
    const time = num(p.parameters['latencyWeightBitsPerSecond']);
    const cost = num(p.parameters['costWeightBitsPerUnit']);
    return cost === null
      ? null
      : { id: `adaptive-${k}-${time}`, label: 'Adaptive, by cost weight', order: cost };
  }
  if (p.family === 'SIMPLE_THRESHOLD') {
    const h = num(p.parameters['entropyThresholdBits']);
    return h === null ? null : { id: 'threshold', label: 'Uncertainty threshold values', order: h };
  }
  return null;
}

function budgetShort(p: RunPolicy): string {
  const b = p.budget;
  if (!b) {
    return '';
  }
  const parts: string[] = [];
  if (b.maxAttempts !== null) {
    parts.push(`${b.maxAttempts} call${b.maxAttempts === 1 ? '' : 's'}`);
  }
  if (b.maxCost !== null) {
    parts.push(`cost ≤ ${b.maxCost}`);
  }
  if (b.maxSimulatedMs !== null) {
    parts.push(`≤ ${b.maxSimulatedMs} ms`);
  }
  return parts.join(', ');
}

/** A readable name of a configuration, e.g. "Adaptive · cost weight 0.01" or "Fixed order · 2 calls". */
export function configLabel(p: RunPolicy): string {
  const role = keyRole(p);
  if (role === 'full' || role === 'repayment') {
    return KEY_ROLES[role].label;
  }
  const parts = [strategyLabel(p.presetId ?? p.family)];
  if (p.family === 'ADAPTIVE') {
    parts.push(`cost weight ${p.parameters['costWeightBitsPerUnit']}`);
    if (num(p.parameters['latencyWeightBitsPerSecond']) !== 0.005) {
      parts.push(`time weight ${p.parameters['latencyWeightBitsPerSecond']}`);
    }
    if (num(p.parameters['sampleSize']) !== 200) {
      parts.push(`K = ${p.parameters['sampleSize']}`);
    }
  }
  if (p.family === 'SIMPLE_THRESHOLD') {
    parts[0] = `Uncertainty threshold ${p.parameters['entropyThresholdBits']}`;
  }
  const budget = budgetShort(p);
  if (budget) {
    parts.push(budget);
  }
  return parts.join(' · ');
}

/**
 * The quality criterion of decision 004, applied to the evaluator's stored paired differences from unbudgeted
 * full acquisition in the same run and scenario: the lower end of the ROC-AUC difference interval is above −0.01
 * and the upper end of the log-loss difference interval is below +0.01 nats. Null if a difference is missing.
 */
export function qualityCriterion(
  differences: Partial<Record<string, MetricDifference>>,
): { met: boolean; rocAucLow: number; logLossHigh: number } | null {
  const roc = differences['rocAuc'];
  const logLoss = differences['logLoss'];
  if (!roc || !logLoss) {
    return null;
  }
  return {
    met: roc.low > -0.01 && logLoss.high < 0.01,
    rocAucLow: roc.low,
    logLossHigh: logLoss.high,
  };
}

export const CRITERION_TEXT =
  'Quality counts as maintained, by a rule fixed before the results were seen, if against full acquisition in the ' +
  'same run and scenario the lower end ' +
  'of the 95% interval of the ROC-AUC difference is above −0.01 and the upper end of the interval of the ' +
  'log-loss difference is below +0.01.';

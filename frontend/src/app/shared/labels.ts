/** Plain-language names for identifiers the backend uses. Unknown identifiers are shown as they are. */

const STRATEGIES: Record<string, string> = {
  ADAPTIVE: 'Adaptive (provider-aware)',
  FULL_ACQUISITION: 'Full acquisition',
  FIXED_ORDER: 'Fixed order',
  STATIC_IMPORTANCE: 'Static importance',
  REPAYMENT_FIRST: 'Repayment first',
  COST_FIRST: 'Cheapest first',
  LATENCY_FIRST: 'Fastest first',
  RANDOM: 'Random order',
  SIMPLE_THRESHOLD: 'Uncertainty threshold',
  INITIAL_ONLY: 'Initial information only',
};

const STOP_REASONS: Record<string, string> = {
  INSUFFICIENT_EXPECTED_BENEFIT: 'Further information was not worth its price',
  ALL_PROVIDERS_ACQUIRED: 'All providers were acquired',
  NO_FEASIBLE_PROVIDERS: 'No provider was left to call',
  BUDGET_EXHAUSTED: 'The budget was used up',
  CONFIDENT_ENOUGH: 'The prediction was certain enough',
  INITIAL_INFORMATION_ONLY: 'The strategy uses the initial information only',
};

const FEATURES: Record<string, string> = {
  LIMIT_BAL: 'Credit limit',
  BILL_AMT1: 'Latest bill amount',
  PAY_AMT1: 'Latest payment amount',
  PAY_0: 'Repayment status, latest month',
};

/** When each strategy family stops, in plain words; a budget can stop any of them earlier. */
const STOP_RULES: Record<string, string> = {
  ADAPTIVE: 'When no remaining provider is expected to be worth its price, or when none is left.',
  FULL_ACQUISITION: 'When every available provider has been called.',
  FIXED_ORDER: 'At the end of its order.',
  STATIC_IMPORTANCE: 'At the end of its order.',
  COST_FIRST: 'When no provider is left to call.',
  LATENCY_FIRST: 'When no provider is left to call.',
  RANDOM: 'When no provider is left to call.',
  SIMPLE_THRESHOLD: 'As soon as the prediction is certain enough, or when no provider is left.',
  INITIAL_ONLY: 'Immediately: it never calls a provider.',
};

const PARAMETERS: Record<string, string> = {
  costWeightBitsPerUnit: 'Price of cost (bits per unit)',
  latencyWeightBitsPerSecond: 'Price of time (bits per second)',
  sampleSize: 'Estimation sample (K records)',
  order: 'Order of providers',
  seed: 'Random seed',
  entropyThresholdBits: 'Uncertainty threshold (bits)',
};

/** The role of a strategy in the study: the proposed one, a baseline, or a reference point. */
export function strategyRole(id: string): 'Proposed' | 'Baseline' | 'Reference' {
  if (id === 'ADAPTIVE') {
    return 'Proposed';
  }
  return id === 'FULL_ACQUISITION' || id === 'INITIAL_ONLY' ? 'Reference' : 'Baseline';
}

export function stopRule(family: string): string {
  return STOP_RULES[family] ?? '';
}

export function parameterLabel(name: string): string {
  return PARAMETERS[name] ?? name;
}

/** A parameter value in plain words: provider orders as names joined by arrows. */
export function parameterValue(value: unknown): string {
  if (Array.isArray(value)) {
    return value.map((v) => providerLabel(String(v))).join(' → ');
  }
  return String(value);
}

/** A budget in plain words, e.g. "At most 1 provider call"; empty if there is none. */
export function budgetText(
  budget: {
    maxAttempts: number | null;
    maxCost: number | null;
    maxSimulatedMs: number | null;
  } | null,
): string {
  if (!budget) {
    return '';
  }
  const parts: string[] = [];
  if (budget.maxAttempts !== null) {
    parts.push(`at most ${budget.maxAttempts} provider call${budget.maxAttempts === 1 ? '' : 's'}`);
  }
  if (budget.maxCost !== null) {
    parts.push(`a cost of at most ${budget.maxCost} unit${budget.maxCost === 1 ? '' : 's'}`);
  }
  if (budget.maxSimulatedMs !== null) {
    parts.push(`at most ${budget.maxSimulatedMs} ms of simulated time`);
  }
  const text = parts.join(', ');
  return text.charAt(0).toUpperCase() + text.slice(1);
}

const SCENARIO_ID = /\b[a-z][a-z0-9]*(?:-[a-z0-9]+)*-v\d+\b/g;
const PROVIDER_ID = /\b[A-Z]+(?:_[A-Z]+)*_HISTORY\b/g;
const PROVIDER_LIST = /\[((?:[A-Z]+(?:_[A-Z]+)*_HISTORY)(?:,\s*[A-Z]+(?:_[A-Z]+)*_HISTORY)*)\]/g;

/**
 * A stored description with scenario IDs replaced by the scenarios' names, e.g. "as in default-v1" ->
 * "as in “Neutral providers”". IDs without a known name are left as they are; the stored text is not changed.
 */
export function withScenarioNames(text: string, nameOf: (id: string) => string | undefined): string {
  return text.replace(SCENARIO_ID, (id) => {
    const name = nameOf(id);
    return name ? `“${name}”` : id;
  });
}

/**
 * A stored description with provider IDs replaced by their names, and bracketed provider lists shown as an
 * order: "[REPAYMENT_HISTORY, PAYMENT_HISTORY]" -> "(Repayment history → Payment history)".
 */
export function withProviderNames(text: string): string {
  return text
    .replace(PROVIDER_LIST, (_, list: string) => `(${list.split(/,\s*/).map(providerLabel).join(' → ')})`)
    .replace(PROVIDER_ID, (id) => providerLabel(id));
}

/** "REPAYMENT_HISTORY" -> "Repayment history". */
export function providerLabel(id: string): string {
  const words = id.toLowerCase().split('_').join(' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

export function strategyLabel(id: string): string {
  return STRATEGIES[id] ?? providerLabel(id);
}

export function stopReasonLabel(reason: string | null): string {
  return reason === null ? '' : (STOP_REASONS[reason] ?? providerLabel(reason));
}

/** A readable name for a dataset column, e.g. "BILL_AMT3" -> "Bill amount, 2 months earlier". */
export function featureLabel(name: string): string {
  if (FEATURES[name]) {
    return FEATURES[name];
  }
  const month = (prefix: string, base: number, text: string): string | null => {
    if (!name.startsWith(prefix)) {
      return null;
    }
    const n = Number(name.slice(prefix.length)) - base;
    return Number.isInteger(n) && n > 0 ? `${text}, ${n} month${n === 1 ? '' : 's'} earlier` : null;
  };
  return month('PAY_AMT', 1, 'Payment amount') ?? month('BILL_AMT', 1, 'Bill amount')
    ?? month('PAY_', 1, 'Repayment status') ?? name;
}

const SHORT_STOP_REASONS: Record<string, string> = {
  INSUFFICIENT_EXPECTED_BENEFIT: 'Not worth the price',
  ALL_PROVIDERS_ACQUIRED: 'All acquired',
  NO_FEASIBLE_PROVIDERS: 'Nothing left to call',
  BUDGET_EXHAUSTED: 'Budget used up',
  CONFIDENT_ENOUGH: 'Certain enough',
  INITIAL_INFORMATION_ONLY: 'Initial information only',
};

/** A short outcome for lists, e.g. "Budget used up"; the full explanation is on the assessment page. */
export function shortStopLabel(reason: string | null): string {
  return reason === null ? '' : (SHORT_STOP_REASONS[reason] ?? stopReasonLabel(reason));
}

/** Categories of provider scenarios, in the order they are offered: the user's own (custom) ones first. */
export const SCENARIO_GROUPS = ['Custom', 'Original', 'Cost', 'Latency', 'Availability', 'Reliability', 'Timeouts', 'Combined'];

/**
 * Scenarios by category, in the order above: custom ones newest first, presets in the backend's order (default
 * first). Categories without scenarios are left out.
 */
export function scenariosByCategory<T extends { id: string; kind: string; createdAt: string }>(
  scenarios: T[],
): { name: string; scenarios: T[] }[] {
  return SCENARIO_GROUPS.map((name) => {
    const inGroup = scenarios.filter((s) => scenarioGroup(s.id, s.kind) === name);
    return {
      name,
      scenarios: name === 'Custom' ? [...inGroup].sort((a, b) => b.createdAt.localeCompare(a.createdAt)) : inGroup,
    };
  }).filter((g) => g.scenarios.length > 0);
}

/** The category of a scenario, from its ID (presets) or its kind (custom scenarios). */
export function scenarioGroup(id: string, kind: string): string {
  if (kind === 'CUSTOM') {
    return 'Custom';
  }
  if (['default-v1', 'costly-repayment-v1', 'repayment-unavailable-v1', 'unreliable-v1'].includes(id)) {
    return 'Original';
  }
  if (id.includes('-cost-')) {
    return 'Cost';
  }
  if (id.includes('latency')) {
    return 'Latency';
  }
  if (id.includes('unavailable') || id.includes('only-')) {
    return 'Availability';
  }
  if (id.includes('failure')) {
    return 'Reliability';
  }
  if (id.includes('timeouts')) {
    return 'Timeouts';
  }
  return 'Combined';
}

/** The badge of the served data split. */
export function splitLabel(split: string | null): string {
  if (split === 'validation') {
    return 'Validation data — development';
  }
  if (split === 'test') {
    return 'Test data — final evaluation';
  }
  return split ?? '';
}

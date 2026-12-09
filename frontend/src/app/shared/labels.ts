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

/** Categories of provider scenarios, in the order they are offered. */
export const SCENARIO_GROUPS = ['Original', 'Cost', 'Latency', 'Availability', 'Reliability', 'Timeouts', 'Combined', 'Custom'];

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

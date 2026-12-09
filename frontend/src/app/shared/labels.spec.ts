import {
  featureLabel,
  providerLabel,
  scenariosByCategory,
  splitLabel,
  stopReasonLabel,
  strategyLabel,
  withProviderNames,
  withScenarioNames,
} from './labels';

describe('labels', () => {
  it('name providers, strategies and stop reasons in plain words', () => {
    expect(providerLabel('REPAYMENT_HISTORY')).toBe('Repayment history');
    expect(strategyLabel('REPAYMENT_FIRST')).toBe('Repayment first');
    expect(strategyLabel('SOMETHING_NEW')).toBe('Something new');
    expect(stopReasonLabel('BUDGET_EXHAUSTED')).toBe('The budget was used up');
    expect(stopReasonLabel(null)).toBe('');
  });

  it('order scenarios with custom ones first, newest first, then presets by category', () => {
    const s = (id: string, kind: string, createdAt = '2026-11-22T00:00:00Z') => ({
      id,
      kind,
      createdAt,
    });
    const groups = scenariosByCategory([
      s('default-v1', 'PRESET'),
      s('repayment-latency-1000-v1', 'PRESET'),
      s('custom-old', 'CUSTOM', '2026-12-01T00:00:00Z'),
      s('payment-cost-5-v1', 'PRESET'),
      s('custom-new', 'CUSTOM', '2026-12-09T00:00:00Z'),
    ]);
    expect(groups.map((g) => g.name)).toEqual(['Custom', 'Original', 'Cost', 'Latency']);
    expect(groups[0].scenarios.map((x) => x.id)).toEqual(['custom-new', 'custom-old']);
  });

  it('show stored descriptions with names instead of scenario and provider IDs', () => {
    const names: Record<string, string> = { 'default-v1': 'Neutral providers' };
    expect(
      withScenarioNames(
        'Payment History costs 5; everything else as in default-v1.',
        (id) => names[id],
      ),
    ).toBe('Payment History costs 5; everything else as in “Neutral providers”.');
    // Unknown IDs stay as they are.
    expect(withScenarioNames('as in other-v2', () => undefined)).toBe('as in other-v2');
    expect(
      withProviderNames(
        'Queries providers in one fixed order [REPAYMENT_HISTORY, BILLING_HISTORY, PAYMENT_HISTORY]; stops',
      ),
    ).toBe(
      'Queries providers in one fixed order (Repayment history → Billing history → Payment history); stops',
    );
    expect(withProviderNames('the best, BILLING_HISTORY, has')).toBe(
      'the best, Billing history, has',
    );
  });

  it('name the dataset columns by their month', () => {
    expect(featureLabel('LIMIT_BAL')).toBe('Credit limit');
    expect(featureLabel('PAY_0')).toBe('Repayment status, latest month');
    expect(featureLabel('PAY_2')).toBe('Repayment status, 1 month earlier');
    expect(featureLabel('PAY_6')).toBe('Repayment status, 5 months earlier');
    expect(featureLabel('BILL_AMT3')).toBe('Bill amount, 2 months earlier');
    expect(featureLabel('PAY_AMT2')).toBe('Payment amount, 1 month earlier');
    expect(featureLabel('UNKNOWN')).toBe('UNKNOWN');
  });

  it('say which data split is served', () => {
    expect(splitLabel('validation')).toBe('Validation data — development');
    expect(splitLabel('test')).toBe('Test data — final evaluation');
  });
});

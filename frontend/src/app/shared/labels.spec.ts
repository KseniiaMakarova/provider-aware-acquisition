import { featureLabel, providerLabel, splitLabel, stopReasonLabel, strategyLabel } from './labels';

describe('labels', () => {
  it('name providers, strategies and stop reasons in plain words', () => {
    expect(providerLabel('REPAYMENT_HISTORY')).toBe('Repayment history');
    expect(strategyLabel('REPAYMENT_FIRST')).toBe('Repayment first');
    expect(strategyLabel('SOMETHING_NEW')).toBe('Something new');
    expect(stopReasonLabel('BUDGET_EXHAUSTED')).toBe('The budget was used up');
    expect(stopReasonLabel(null)).toBe('');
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

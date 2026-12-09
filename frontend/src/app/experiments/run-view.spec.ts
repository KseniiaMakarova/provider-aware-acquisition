import { RunPolicy } from '../api/models';
import { configLabel, keyRole, qualityCriterion, roleRank, sweep } from './run-view';
import { policy } from './testing';

const adaptive = (index: number, cost: number, budget: RunPolicy['budget'] = null) =>
  policy(index, {
    presetId: 'ADAPTIVE',
    family: 'ADAPTIVE',
    parameters: { costWeightBitsPerUnit: cost, latencyWeightBitsPerSecond: 0.005, sampleSize: 200 },
    budget,
  });
const threshold = (index: number, h: number) =>
  policy(index, {
    presetId: 'SIMPLE_THRESHOLD',
    family: 'SIMPLE_THRESHOLD',
    parameters: { entropyThresholdBits: h },
  });

describe('run view', () => {
  it('finds the four key configurations of the study and nothing else', () => {
    expect(keyRole(adaptive(0, 0.005))).toBe('selected');
    expect(keyRole(adaptive(1, 0.01))).toBeNull();
    // The selected weights with a budget are a different configuration.
    expect(
      keyRole(adaptive(2, 0.005, { maxAttempts: 1, maxCost: null, maxSimulatedMs: null })),
    ).toBeNull();
    expect(keyRole(policy(3, {}))).toBe('full');
    expect(
      keyRole(policy(4, { budget: { maxAttempts: 2, maxCost: null, maxSimulatedMs: null } })),
    ).toBeNull();
    expect(keyRole(policy(5, { presetId: 'REPAYMENT_FIRST', family: 'STATIC_IMPORTANCE' }))).toBe(
      'repayment',
    );
    expect(keyRole(threshold(6, 0.65))).toBe('threshold');
    expect(keyRole(threshold(7, 0.7))).toBeNull();
  });

  it('orders key configurations first and names the others readably', () => {
    const ranks = [threshold(0, 0.65), policy(1, {}), adaptive(2, 0.005), adaptive(3, 0.02)].map(
      roleRank,
    );
    expect(ranks[2]).toBeLessThan(ranks[1]);
    expect(ranks[1]).toBeLessThan(ranks[0]);
    expect(ranks[0]).toBeLessThan(ranks[3]);

    expect(configLabel(adaptive(0, 0.02))).toBe('Adaptive (provider-aware) · cost weight 0.02');
    expect(
      configLabel(adaptive(0, 0.005, { maxAttempts: 1, maxCost: null, maxSimulatedMs: null })),
    ).toBe('Adaptive (provider-aware) · cost weight 0.005 · 1 call');
    expect(configLabel(threshold(0, 0.8))).toBe('Uncertainty threshold 0.8');
    expect(
      configLabel(
        policy(0, {
          presetId: 'COST_FIRST',
          family: 'COST_FIRST',
          budget: { maxAttempts: null, maxCost: 2, maxSimulatedMs: null },
        }),
      ),
    ).toBe('Cheapest first · cost ≤ 2');
  });

  it('joins only parameter sweeps without a budget', () => {
    expect(sweep(adaptive(0, 0.01))).toEqual({
      id: 'adaptive-200-0.005',
      label: 'Adaptive, by cost weight',
      order: 0.01,
    });
    expect(sweep(threshold(0, 0.6))?.id).toBe('threshold');
    expect(
      sweep(adaptive(0, 0.005, { maxAttempts: 1, maxCost: null, maxSimulatedMs: null })),
    ).toBeNull();
    expect(
      sweep(policy(0, { presetId: 'REPAYMENT_FIRST', family: 'STATIC_IMPORTANCE' })),
    ).toBeNull();
    expect(sweep(policy(0, {}))).toBeNull();
  });

  it('applies the quality criterion of decision 004 to the stored paired intervals', () => {
    const d = (rocLow: number, logHigh: number) => ({
      rocAuc: { difference: 0, low: rocLow, high: 0.01 },
      logLoss: { difference: 0, low: -0.01, high: logHigh },
    });
    expect(qualityCriterion(d(-0.0025, 0.0003))?.met).toBe(true);
    // repayment-cost-20-v1: the ROC-AUC interval reaches below −0.01.
    expect(qualityCriterion(d(-0.0158, 0.0112))?.met).toBe(false);
    expect(qualityCriterion(d(-0.005, 0.0101))?.met).toBe(false);
    expect(qualityCriterion(d(-0.01, 0))?.met).toBe(false); // the limits are strict
    expect(qualityCriterion({ rocAuc: { difference: 0, low: 0, high: 0 } })).toBeNull();
  });
});

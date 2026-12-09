import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import {
  ExperimentRunInfo,
  MetricName,
  RunEvaluation,
  RunSummary,
  RunSummaryGroup,
} from '../api/models';
import { STUDY_RUNS } from './run-view';
import { StudyPage } from './study-page';
import { policy } from './testing';

const RUN_ID = STUDY_RUNS[0].id;

const POLICIES = [
  policy(0, {}),
  policy(1, {
    presetId: 'REPAYMENT_FIRST',
    family: 'STATIC_IMPORTANCE',
    budget: { maxAttempts: 1, maxCost: null, maxSimulatedMs: null },
  }),
  policy(2, {
    presetId: 'SIMPLE_THRESHOLD',
    family: 'SIMPLE_THRESHOLD',
    parameters: { entropyThresholdBits: 0.65 },
  }),
  policy(3, {
    presetId: 'ADAPTIVE',
    family: 'ADAPTIVE',
    parameters: {
      costWeightBitsPerUnit: 0.005,
      latencyWeightBitsPerSecond: 0.005,
      sampleSize: 200,
    },
  }),
  policy(4, {
    presetId: 'ADAPTIVE',
    family: 'ADAPTIVE',
    parameters: { costWeightBitsPerUnit: 0.02, latencyWeightBitsPerSecond: 0.005, sampleSize: 200 },
  }),
];

function run(overrides: Partial<ExperimentRunInfo> = {}): ExperimentRunInfo {
  return {
    id: RUN_ID,
    name: 'WP-G original (validation)',
    status: 'COMPLETED',
    datasetSplit: 'validation',
    accessMode: 'DEVELOPMENT',
    recordSelection: { mode: 'ALL', sampleSize: null, seed: null },
    recordCount: 4500,
    replicates: 5,
    policies: POLICIES,
    scenarios: [
      { index: 0, scenario: { version: 'default-v1', description: 'Neutral baseline.', seed: 42 } },
      {
        index: 1,
        scenario: {
          version: 'repayment-cost-20-v1',
          description: 'Repayment History costs 20.',
          seed: 42,
        },
      },
    ],
    featureConfigVersion: 'fg-2',
    modelVersion: 'mask-hgb-fg-2-d17dd85b',
    referenceVersion: 'ref-fg-2-60c26635',
    codeVersion: 'cc8b2df',
    configHash: STUDY_RUNS[0].configHash,
    totalUnits: 45000,
    doneUnits: 45000,
    failedUnits: 0,
    progress: 1,
    error: null,
    createdAt: '2026-12-09T12:10:00Z',
    startedAt: '2026-12-09T12:10:00Z',
    finishedAt: '2026-12-09T12:20:00Z',
    evaluated: true,
    evaluationStatus: 'OK',
    evaluationNote: null,
    ...overrides,
  };
}

const m = (value: number, low = value - 0.01, high = value + 0.01) => ({
  value,
  low,
  high,
  replicateSd: 0,
});
const d = (difference: number, low: number, high: number) => ({ difference, low, high });

/** Cost and ROC-AUC per policy; scenario 1 makes the selected adaptive miss the criterion. */
const COST = [3, 1, 1.42, 1.41, 1.0];
const ROC = [0.7719, 0.7738, 0.7508, 0.7735, 0.772];

function evaluation(): RunEvaluation {
  const groups = [0, 1].flatMap((s) =>
    POLICIES.map((p) => ({
      policyIndex: p.index,
      scenarioIndex: s,
      policyKey: p.key,
      scenarioId: s === 0 ? 'default-v1' : 'repayment-cost-20-v1',
      replicates: 1,
      metrics: {
        rocAuc: m(ROC[p.index] - s * 0.01),
        prAuc: m(0.54),
        logLoss: m(0.435),
        brier: m(0.137),
        cost: m(
          COST[p.index] * (s + 1),
          COST[p.index] * (s + 1) - 0.05,
          COST[p.index] * (s + 1) + 0.05,
        ),
        simulatedMs: m(200 * COST[p.index], 190 * COST[p.index], 210 * COST[p.index]),
      } as Partial<Record<MetricName, ReturnType<typeof m>>>,
    })),
  );
  const comparisons = [0, 1].flatMap((s) =>
    POLICIES.filter((p) => p.index !== 0).map((p) => ({
      policyIndex: p.index,
      scenarioIndex: s,
      referencePolicyIndex: 0,
      scenarioId: s === 0 ? 'default-v1' : 'repayment-cost-20-v1',
      differences: {
        rocAuc:
          s === 0 && p.index === 3 ? d(0.0017, -0.0025, 0.0059) : d(-0.0084, -0.0158, -0.0005),
        logLoss: s === 0 && p.index === 3 ? d(-0.0021, -0.0048, 0.0003) : d(0.0055, 0.0001, 0.0112),
        brier: d(0, -0.001, 0.001),
        cost: d(-1.59, -1.6, -1.58),
        simulatedMs: d(-320, -330, -310),
      },
    })),
  );
  return {
    experimentId: RUN_ID,
    status: 'OK',
    evaluatedAt: '2026-12-09T12:21:00Z',
    error: null,
    evaluation: {
      records: 4500,
      complete: true,
      evaluatorVersion: 'eval-v1',
      bootstrap: { seed: 1, samples: 2000 },
      conventions: {},
      groups,
      comparisons,
      equivalentBehavior: [{ scenarioIndex: 0, scenarioId: 'default-v1', policyIndices: [1, 4] }],
    },
  };
}

function summary(): RunSummary {
  return {
    experimentId: RUN_ID,
    status: 'COMPLETED',
    doneUnits: 45000,
    totalUnits: 45000,
    groups: [0, 1].flatMap((s) =>
      POLICIES.map((p): RunSummaryGroup => ({
        policyIndex: p.index,
        policyKey: p.key,
        scenarioIndex: s,
        scenarioId: s === 0 ? 'default-v1' : 'repayment-cost-20-v1',
        summary: {
          units: 4500,
          errors: 0,
          records: 4500,
          replicates: 1,
          cost: { mean: COST[p.index], median: 1, p95: 3 },
          simulatedMs: { mean: 200 * COST[p.index], median: 200, p95: 600 },
          attemptsMean: COST[p.index],
          acquisitionsMean: COST[p.index],
          failuresMean: 0,
          timeoutsMean: 0,
          stopReasons:
            p.index === 0
              ? { ALL_PROVIDERS_ACQUIRED: 1 }
              : { INSUFFICIENT_EXPECTED_BENEFIT: 0.6, ALL_PROVIDERS_ACQUIRED: 0.4 },
          providers: {
            REPAYMENT_HISTORY: { attempted: 1, acquired: 1 },
            BILLING_HISTORY: { attempted: 0.5, acquired: 0.4 },
          },
        },
      })),
    ),
  };
}

const settle = (ms = 0) => new Promise((resolve) => setTimeout(resolve, ms));

describe('Experiments', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MATERIAL_ANIMATIONS, useValue: { animationsDisabled: true } },
        provideRouter([{ path: 'experiments', component: StudyPage }]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => {
    // The pages only read: nothing is ever started, cancelled, resumed or stored.
    http.expectNone((r) => r.method !== 'GET');
    http.verify();
  });

  async function render(): Promise<HTMLElement> {
    await settle();
    harness.detectChanges();
    await harness.fixture.whenStable();
    harness.detectChanges();
    return harness.routeNativeElement!;
  }

  function scenarios(): void {
    http.expectOne('/api/v1/scenarios').flush({
      defaultScenario: 'default-v1',
      scenarios: [
        {
          id: 'default-v1',
          displayName: 'Neutral providers',
          description: null,
          kind: 'PRESET',
          seed: 42,
          isDefault: true,
          createdAt: '',
          archivedAt: null,
          providers: [],
        },
        {
          id: 'repayment-cost-20-v1',
          displayName: 'Repayment History costs 20',
          description: null,
          kind: 'PRESET',
          seed: 42,
          isDefault: false,
          createdAt: '',
          archivedAt: null,
          providers: [],
        },
      ],
    });
  }

  async function openStudy(query = '', runs = [run()]): Promise<HTMLElement> {
    await harness.navigateByUrl(`/experiments${query}`);
    http.expectOne((r) => r.url === '/api/v1/experiments').flush({ experiments: runs });
    await render();
    return harness.routeNativeElement!;
  }

  async function loadStudy(query = ''): Promise<HTMLElement> {
    await openStudy(query);
    http.expectOne(`/api/v1/experiments/${RUN_ID}/evaluation`).flush(evaluation());
    scenarios();
    await render();
    http.expectOne(`/api/v1/experiments/${RUN_ID}/summary`).flush(summary());
    return render();
  }

  it('leads with the conclusions and names the scenarios where the criterion is not met', async () => {
    const element = await loadStudy();
    expect(element.querySelector('[data-testid="study-met"]')?.textContent).toContain(
      '1 of 2 scenarios',
    );
    expect(element.textContent).toContain('−53%');
    expect(element.textContent).toContain('0.7735');
    const notMet = element.querySelector('[data-testid="not-met"]')!.textContent!;
    expect(notMet).toContain('Repayment History costs 20');
    expect(notMet).toContain('−0.0158');
    expect(notMet).not.toContain('Neutral providers');
    // The default scenario is shown first, with its verdict from the stored intervals.
    expect(element.querySelector('[data-testid="criterion"]')?.textContent).toContain(
      'Quality-preservation criterion met.',
    );
    const rows = Array.from(element.querySelectorAll('[data-testid="study-table"] tbody tr'));
    expect(rows.length).toBe(2);
    expect(rows[1].textContent).toContain('Not met');
  });

  it('shows the four key strategies first and every configuration on request', async () => {
    const element = await loadStudy();
    const compare = () =>
      Array.from(element.querySelectorAll('[data-testid="comparison-table"] tbody tr'));
    expect(compare().length).toBe(4);
    expect(compare()[0].textContent).toContain('Selected adaptive');
    expect(compare()[0].textContent).toContain('1.41');
    expect(compare()[2].textContent).toContain(
      'Same decisions as Adaptive (provider-aware) · cost weight 0.02',
    );
    const chart = () => element.querySelector('[data-testid="tradeoff-chart"]')!;
    expect(chart().querySelectorAll('g.pt').length).toBe(4);
    const labels = Array.from(chart().querySelectorAll('text.label')).map((t) =>
      t.textContent?.trim(),
    );
    expect(labels).toEqual(
      expect.arrayContaining([
        'Selected adaptive',
        'Full acquisition',
        'Repayment first',
        'Uncertainty threshold 0.65',
      ]),
    );

    (element.querySelector('[data-testid="show-all"] button') as HTMLButtonElement).click();
    await render();
    expect(compare().length).toBe(5);
    expect(chart().querySelectorAll('g.pt').length).toBe(5);
    // Only the adaptive sweep has two points here, so one line; the threshold alone is a point.
    expect(chart().querySelectorAll('polyline').length).toBe(1);
  });

  it('selects a scenario by link, and says plainly where the quality-preservation criterion is not met', async () => {
    const element = await loadStudy('?scenario=repayment-cost-20-v1');
    expect(element.querySelector('[data-testid="criterion"]')?.textContent).toContain(
      'Quality-preservation criterion not met.',
    );
    const first = element.querySelector('[data-testid="comparison-table"] tbody tr')!.textContent!;
    expect(first).toContain('Not met');
    expect(first).toContain('2.82'); // cost in that scenario, from the stored evaluation
  });

  it('does not count a run with a study ID but another configuration', async () => {
    const element = await openStudy('', [run({ configHash: 'something else' })]);
    expect(element.querySelector('[data-testid="no-study"]')).not.toBeNull();
    expect(element.textContent).toContain('different configuration');
  });

  it('states the key findings from the stored results, with the limitations in plain words', async () => {
    const element = await loadStudy();
    const findings = element.querySelector('[data-testid="findings"]')!.textContent!;
    expect(findings).toContain('cut the mean acquisition cost per account by 53%');
    // Repayment first: cheaper and similar quality with neutral providers.
    expect(findings).toContain('1.00 unit');
    expect(findings).toContain('0.7738');
    expect(findings).toContain('Validation evidence only');
    const limits = element.querySelector('[data-testid="not-met"]')!.textContent!;
    expect(limits).toMatch(/quality-preservation criterion not met in\s+1\s+scenario\b/);
    // The fixture's interval lies entirely below zero, so the page says so.
    expect(limits).toContain('entirely below zero');
    expect(limits).toContain('should not be treated as negligible');
  });

  it('shows the four key strategies in provider use, with its own switch for all configurations', async () => {
    const element = await loadStudy();
    const providerRows = () =>
      element.querySelectorAll('[data-testid="providers-table"] tbody tr').length;
    expect(providerRows()).toBe(4);
    (
      element.querySelector('[data-testid="show-all-providers"] button') as HTMLButtonElement
    ).click();
    await render();
    expect(providerRows()).toBe(5);
    // The comparison table keeps its own setting.
    expect(element.querySelectorAll('[data-testid="comparison-table"] tbody tr').length).toBe(4);

    // So does the folded section with all metrics.
    (
      element.querySelector('[data-testid="all-metrics"] mat-expansion-panel-header') as HTMLElement
    ).click();
    await render();
    const metricRows = () =>
      element.querySelectorAll('[data-testid="quality-table"] tbody tr').length;
    expect(metricRows()).toBe(4);
    (element.querySelector('[data-testid="show-all-metrics"] button') as HTMLButtonElement).click();
    await render();
    expect(metricRows()).toBe(5);
    expect(element.querySelectorAll('[data-testid="differences-table"] tbody tr').length).toBe(5);
    expect(element.querySelectorAll('[data-testid="comparison-table"] tbody tr').length).toBe(4);
  });

  it('shows one account across strategies without values or labels', async () => {
    const element = await loadStudy();
    (
      element.querySelector('[data-testid="cases-panel"] mat-expansion-panel-header') as HTMLElement
    ).click();
    await render();
    const input = element.querySelector('[data-testid="case-account"]') as HTMLInputElement;
    input.value = '4';
    input.dispatchEvent(new Event('input'));
    await render();
    (element.querySelector('[data-testid="case-show"]') as HTMLButtonElement).click();
    const request = http.expectOne((r) => r.url === `/api/v1/experiments/${RUN_ID}/results`);
    expect(request.request.params.get('recordId')).toBe('4');
    expect(request.request.params.get('scenarioIndex')).toBe('0');
    request.flush({
      total: 1,
      results: [
        {
          policyIndex: 3,
          scenarioIndex: 0,
          recordId: '4',
          replicate: 1,
          status: 'OK',
          initialProbability: 0.256,
          finalProbability: 0.146,
          totalCost: 1,
          simulatedMs: 200,
          attempts: 1,
          acquisitions: 1,
          stopReason: 'INSUFFICIENT_EXPECTED_BENEFIT',
          error: null,
          steps: [{ providerId: 'REPAYMENT_HISTORY', outcome: 'SUCCESS', probabilityAfter: 0.146 }],
        },
      ],
    });
    await render();
    const table = element.querySelector('[data-testid="case-table"]')!.textContent!;
    expect(table).toContain('Selected adaptive');
    expect(table).toContain('25.6%');
    expect(table).toContain('Repayment history');
    expect(table).toContain('Not worth the price');
  });
});

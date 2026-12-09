import { expect, test } from '@playwright/test';

/**
 * The experiment pages only read. The test copy has no runs and none are created: the list is checked against
 * the real backend, and a run page against fixed API answers given by the test.
 */
test('the experiments section is the read-only validation study, with no run history', async ({
  page,
}) => {
  const writes: string[] = [];
  page.on('request', (r) => {
    if (r.url().includes('/api/v1/') && r.method() !== 'GET') {
      writes.push(`${r.method()} ${r.url()}`);
    }
  });
  await page.goto('/experiments');
  await expect(page.getByRole('heading', { name: 'Validation study', level: 1 })).toBeVisible();
  // The test copy has none of the study's runs, and the page says so instead of showing empty results.
  await expect(page.getByTestId('no-study')).toBeVisible();
  await expect(
    page.getByRole('button', { name: /new experiment|start|cancel|resume/i }),
  ).toHaveCount(0);
  await expect(page.getByText(/run history/i)).toHaveCount(0);
  await page.goto('/experiments/runs');
  await expect(page).toHaveURL(/\/overview$/); // no such page in the app
  expect(writes).toEqual([]);
});
/** The first run of the validation study, with its recorded configuration hash (experiments/validation/study.json). */
const ID = 'e1c84fd9-1555-4303-bc0c-bec29a076f2f';
const HASH = '02ddf853abe97f0984516aeb964ea2bb45babdcd015feb3b3050d68b72eb40b8';
const key = (i: number) => `key-${i}`;
const POLICIES = [
  {
    index: 0,
    presetId: 'FULL_ACQUISITION',
    family: 'FULL_ACQUISITION',
    version: 'v1',
    parameters: {},
    budget: null,
    key: key(0),
  },
  {
    index: 1,
    presetId: 'REPAYMENT_FIRST',
    family: 'STATIC_IMPORTANCE',
    version: 'v1',
    parameters: {},
    budget: { maxAttempts: 1, maxCost: null, maxSimulatedMs: null },
    key: key(1),
  },
  {
    index: 2,
    presetId: 'SIMPLE_THRESHOLD',
    family: 'SIMPLE_THRESHOLD',
    version: 'v1',
    parameters: { entropyThresholdBits: 0.65 },
    budget: null,
    key: key(2),
  },
  {
    index: 3,
    presetId: 'ADAPTIVE',
    family: 'ADAPTIVE',
    version: 'v1',
    parameters: {
      costWeightBitsPerUnit: 0.005,
      latencyWeightBitsPerSecond: 0.005,
      sampleSize: 200,
    },
    budget: null,
    key: key(3),
  },
];
const COST = [3, 1, 1.42, 1.41];
const ROC = [0.7719, 0.7738, 0.7508, 0.7735];
const m = (value: number) => ({ value, low: value - 0.015, high: value + 0.015, replicateSd: 0 });

const RUN = {
  id: ID,
  name: 'Browser test run',
  status: 'COMPLETED',
  datasetSplit: 'validation',
  accessMode: 'DEVELOPMENT',
  recordSelection: { mode: 'ALL', sampleSize: null, seed: null },
  recordCount: 4500,
  replicates: 1,
  policies: POLICIES,
  scenarios: [
    { index: 0, scenario: { version: 'default-v1', description: 'Neutral baseline.', seed: 42 } },
  ],
  featureConfigVersion: 'fg-2',
  modelVersion: 'm',
  referenceVersion: 'r',
  codeVersion: 'c',
  configHash: HASH,
  totalUnits: 18000,
  doneUnits: 18000,
  failedUnits: 0,
  progress: 1,
  error: null,
  createdAt: '2026-12-09T12:00:00Z',
  startedAt: '2026-12-09T12:00:00Z',
  finishedAt: '2026-12-09T12:05:00Z',
  evaluated: true,
  evaluationStatus: 'OK',
  evaluationNote: null,
};
const SUMMARY = {
  experimentId: ID,
  status: 'COMPLETED',
  doneUnits: 18000,
  totalUnits: 18000,
  groups: POLICIES.map((p) => ({
    policyIndex: p.index,
    policyKey: p.key,
    scenarioIndex: 0,
    scenarioId: 'default-v1',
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
      stopReasons: { ALL_PROVIDERS_ACQUIRED: 1 },
      providers: { REPAYMENT_HISTORY: { attempted: 1, acquired: 1 } },
    },
  })),
};
const EVALUATION = {
  experimentId: ID,
  status: 'OK',
  evaluatedAt: '2026-12-09T12:06:00Z',
  error: null,
  evaluation: {
    records: 4500,
    complete: true,
    evaluatorVersion: 'eval-v1',
    bootstrap: { seed: 1, samples: 2000 },
    conventions: {},
    equivalentBehavior: [],
    groups: POLICIES.map((p) => ({
      policyIndex: p.index,
      scenarioIndex: 0,
      policyKey: p.key,
      scenarioId: 'default-v1',
      replicates: 1,
      metrics: {
        rocAuc: m(ROC[p.index]),
        logLoss: m(0.435),
        brier: m(0.137),
        prAuc: m(0.54),
        cost: m(COST[p.index]),
        simulatedMs: m(200 * COST[p.index]),
      },
    })),
    comparisons: POLICIES.slice(1).map((p) => ({
      policyIndex: p.index,
      scenarioIndex: 0,
      referencePolicyIndex: 0,
      scenarioId: 'default-v1',
      differences: {
        rocAuc: { difference: 0.0017, low: -0.0025, high: 0.0059 },
        logLoss: { difference: -0.002, low: -0.0048, high: 0.0003 },
        brier: { difference: 0, low: -0.001, high: 0.001 },
        cost: { difference: -1.59, low: -1.6, high: -1.58 },
        simulatedMs: { difference: -320, low: -330, high: -310 },
      },
    })),
  },
};

test('the study leads with its findings and shows a scenario with the four key strategies', async ({
  page,
}, info) => {
  // Fixed API answers for the study's first run only; the test copy has no runs.
  await page.route('**/api/v1/experiments?limit=200', (r) =>
    r.fulfill({ json: { experiments: [RUN] } }),
  );
  await page.route(`**/api/v1/experiments/${ID}/summary`, (r) => r.fulfill({ json: SUMMARY }));
  await page.route(`**/api/v1/experiments/${ID}/evaluation`, (r) =>
    r.fulfill({ json: EVALUATION }),
  );

  await page.goto('/experiments');
  await expect(page.getByTestId('study-met')).toContainText('1 of 1 scenarios');
  await expect(page.getByTestId('findings')).toContainText(
    'cut the mean acquisition cost per account by 53%',
  );
  await expect(page.getByTestId('criterion')).toContainText('Quality-preservation criterion met.');
  await expect(page.locator('.key-strip')).toContainText('Selected adaptive');

  const chart = page.getByTestId('tradeoff-chart');
  await expect(chart.locator('g.pt')).toHaveCount(4);
  for (const label of [
    'Selected adaptive',
    'Full acquisition',
    'Repayment first',
    'Uncertainty threshold 0.65',
  ]) {
    await expect(chart.locator('text.label', { hasText: label })).toBeVisible();
  }
  await page.getByTestId('axis-time').click();
  await expect(chart).toContainText('Mean simulated time per account (s)');
  await expect(page.getByTestId('providers-table').locator('tbody tr')).toHaveCount(4);
  await page.screenshot({ path: info.outputPath('study.png'), fullPage: true });

  await page.getByTestId('all-metrics').locator('mat-expansion-panel-header').click();
  await expect(page.getByTestId('differences-table')).toContainText('Reference');
});

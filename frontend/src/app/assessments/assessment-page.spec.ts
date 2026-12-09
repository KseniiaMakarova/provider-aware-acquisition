import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import {
  AdvanceResponse,
  DecisionDetails,
  ProviderCharacteristics,
  ProviderInfo,
  Session,
  StepView,
} from '../api/models';
import { AssessmentPage } from './assessment-page';

const FEATURES: Record<string, string[]> = {
  REPAYMENT_HISTORY: ['PAY_0', 'PAY_2', 'PAY_3', 'PAY_4', 'PAY_5', 'PAY_6'],
  BILLING_HISTORY: ['BILL_AMT2', 'BILL_AMT3', 'BILL_AMT4', 'BILL_AMT5', 'BILL_AMT6'],
  PAYMENT_HISTORY: ['PAY_AMT2', 'PAY_AMT3', 'PAY_AMT4', 'PAY_AMT5', 'PAY_AMT6'],
};
const IDS = Object.keys(FEATURES);

function characteristics(
  id: string,
  overrides: Partial<ProviderCharacteristics> = {},
): ProviderCharacteristics {
  return {
    id,
    description: `${id} description`,
    cost: 1,
    latencyMs: 200,
    latencyJitterMs: 0,
    timeoutMs: null,
    available: true,
    failureRate: 0,
    timeoutProbability: 0,
    expectedLatencyMs: 200,
    successProbability: 1,
    ...overrides,
  };
}

const PROVIDERS: ProviderInfo[] = IDS.map((id) => ({
  ...characteristics(id),
  suppliedFeatures: FEATURES[id],
}));

const SCENARIOS = {
  defaultScenario: 'default-v1',
  scenarios: [
    {
      id: 'default-v1',
      displayName: 'Neutral providers',
      description: 'Neutral scenario',
      kind: 'PRESET',
      seed: 42,
      isDefault: true,
      createdAt: '2026-11-22T21:54:42Z',
      archivedAt: null,
      providers: PROVIDERS,
    },
    {
      id: 'costly-repayment-v1',
      displayName: 'Expensive Repayment History',
      description: 'Repayment is expensive',
      kind: 'PRESET',
      seed: 42,
      isDefault: false,
      createdAt: '2026-11-22T21:54:42Z',
      archivedAt: null,
      providers: PROVIDERS.map((p) => (p.id === 'REPAYMENT_HISTORY' ? { ...p, cost: 10 } : p)),
    },
  ],
};

/** Hidden values of record 4 that must never appear before acquisition (the page never receives them). */
const INITIAL = { LIMIT_BAL: 50000, BILL_AMT1: 46990, PAY_AMT1: 2000 };
const REPAYMENT_VALUES = { PAY_0: 0, PAY_2: 0, PAY_3: 0, PAY_4: 0, PAY_5: 0, PAY_6: 0 };

function session(overrides: Partial<Session> = {}): Session {
  const initialPrediction = {
    sequenceNumber: 0,
    probability: 0.2564,
    observedMask: Object.keys(INITIAL),
    modelVersion: 'mask-hgb-fg-2-d17dd85b',
    createdAt: '2026-11-23T10:00:00Z',
  };
  return {
    sessionId: 's-1',
    recordId: '4',
    status: 'ACTIVE',
    policyId: 'ADAPTIVE',
    datasetSplit: 'validation',
    scenarioVersion: 'default-v1',
    providers: IDS.map((id) => characteristics(id)),
    featureConfigVersion: 'fg-2',
    modelVersion: 'mask-hgb-fg-2-d17dd85b',
    observedFeatures: { ...INITIAL },
    observedMask: Object.keys(INITIAL),
    acquiredProviders: [],
    remainingProviders: [...IDS],
    latestPrediction: initialPrediction,
    predictions: [initialPrediction],
    steps: [],
    totalCost: 0,
    accumulatedSimulatedMs: 0,
    executionMs: 12,
    stopReason: null,
    stopExplanation: null,
    stopDecision: null,
    createdAt: '2026-11-23T10:00:00Z',
    policy: {
      presetId: 'ADAPTIVE',
      family: 'ADAPTIVE',
      version: 'adaptive-v1',
      parameters: {
        sampleSize: 100,
        costWeightBitsPerUnit: 0.01,
        latencyWeightBitsPerSecond: 0.005,
      },
      budget: null,
      key: 'ADAPTIVE@adaptive-v1[costWeightBitsPerUnit=0.01,latencyWeightBitsPerSecond=0.005,sampleSize=100]',
    },
    ...overrides,
  };
}

function decision(
  action: 'ACQUIRE' | 'STOP',
  selected: string | null,
  acquired: string[] = [],
): DecisionDetails {
  const gains: Record<string, number> = {
    REPAYMENT_HISTORY: 0.0703,
    BILLING_HISTORY: 0.0011,
    PAYMENT_HISTORY: 0.0012,
  };
  return {
    policyId: 'ADAPTIVE',
    policyVersion: 'adaptive-v1',
    parameters: { sampleSize: 100, costWeightBitsPerUnit: 0.01, latencyWeightBitsPerSecond: 0.005 },
    action,
    estimation: {
      method: 'knn-eig-v1',
      sampleSize: 100,
      referenceVersion: 'ref-fg-2-60c26635',
      modelVersion: 'mask-hgb-fg-2-d17dd85b',
      currentProbability: 0.2564,
    },
    candidates: IDS.map((id) => {
      const evaluated = !acquired.includes(id);
      return {
        ...characteristics(id),
        providerId: id,
        status: evaluated ? 'FEASIBLE' : 'ACQUIRED',
        expectedInformationGainBits: evaluated ? gains[id] : null,
        expectedProbability: evaluated ? 0.25 : null,
        expectedAbsoluteChange: evaluated ? 0.05 : null,
        price: evaluated ? 0.011 : null,
        score: evaluated ? gains[id] - 0.011 : null,
        selected: id === selected,
      };
    }),
  };
}

function repaymentStep(): StepView {
  return {
    stepNumber: 1,
    providerId: 'REPAYMENT_HISTORY',
    status: 'SUCCESS',
    decisionReason: 'REPAYMENT_HISTORY has the highest positive score: 0.0593 bits',
    failureType: null,
    failureReason: null,
    acquiredFeatures: REPAYMENT_VALUES,
    chargedCost: 1,
    simulatedLatencyMs: 200,
    predictionSequenceNumber: 1,
    decisionDetails: decision('ACQUIRE', 'REPAYMENT_HISTORY'),
  };
}

function afterRepayment(): Session {
  const base = session();
  const prediction = {
    ...base.latestPrediction,
    sequenceNumber: 1,
    probability: 0.1455,
    observedMask: [...base.observedMask, ...FEATURES['REPAYMENT_HISTORY']],
  };
  return session({
    observedFeatures: { ...INITIAL, ...REPAYMENT_VALUES },
    observedMask: prediction.observedMask,
    acquiredProviders: ['REPAYMENT_HISTORY'],
    remainingProviders: ['BILLING_HISTORY', 'PAYMENT_HISTORY'],
    latestPrediction: prediction,
    predictions: [base.latestPrediction, prediction],
    steps: [repaymentStep()],
    totalCost: 1,
    accumulatedSimulatedMs: 200,
  });
}

const STOP_EXPLANATION =
  'No provider is worth its price: the best, PAYMENT_HISTORY, has score -0.0098 bits';

function stopped(): Session {
  return {
    ...afterRepayment(),
    status: 'COMPLETED',
    remainingProviders: [],
    stopReason: 'INSUFFICIENT_EXPECTED_BENEFIT',
    stopExplanation: STOP_EXPLANATION,
    stopDecision: decision('STOP', null, ['REPAYMENT_HISTORY']),
  };
}

/** Lets pending promise continuations run. */
const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

describe('AssessmentPage', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;
  let element: HTMLElement;

  async function render(): Promise<void> {
    await settle();
    harness.detectChanges();
    await harness.fixture.whenStable();
  }

  function button(testId: string): HTMLButtonElement {
    return element.querySelector(`[data-testid="${testId}"]`) as HTMLButtonElement;
  }

  /** Opens /assessments/s-1 and answers the page's requests. */
  async function open(stored: Session): Promise<void> {
    await harness.navigateByUrl('/assessments/s-1');
    element = harness.routeNativeElement!;
    http
      .expectOne('/api/v1/providers')
      .flush({ scenarioVersion: 'default-v1', providers: PROVIDERS });
    http.expectOne('/api/v1/scenarios').flush(SCENARIOS);
    http.expectOne('/api/v1/sessions/s-1').flush(stored);
    await render();
  }

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([{ path: 'assessments/:id', component: AssessmentPage }]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => http.verify());

  it('shows the business view with only the information observed so far', async () => {
    await open(session());

    expect(element.textContent).toContain('Account 4');
    expect(element.textContent).toContain('Adaptive (provider-aware)');
    expect(element.textContent).toContain('Neutral providers');
    expect(element.querySelector('[data-testid="probability"]')?.textContent?.trim()).toBe('25.6%');
    expect(element.textContent).toContain('Experimental model output, not a credit decision');
    expect(element.textContent).toContain('Credit limit');
    expect(element.querySelector('[data-testid="status"]')?.textContent?.trim()).toBe(
      'In progress',
    );
    const repayment = element.querySelector('[data-testid="group-REPAYMENT_HISTORY"]')!;
    expect(repayment.textContent).toContain('not acquired');
    expect(repayment.textContent).toContain('6 values, not acquired');
    expect(repayment.querySelector('dl')).toBeNull();
    // The technical details exist but are collapsed.
    const header = element.querySelector('[data-testid="technical"] mat-expansion-panel-header')!;
    expect(header.getAttribute('aria-expanded')).toBe('false');
  });

  it('shows the decision, the acquired values and the new estimate after one step', async () => {
    await open(session());

    button('next').click();
    const response: AdvanceResponse = {
      outcome: 'ACQUIRED',
      decisionReason: 'REPAYMENT_HISTORY has the highest positive score: 0.0593 bits',
      decision: decision('ACQUIRE', 'REPAYMENT_HISTORY'),
      step: repaymentStep(),
      session: afterRepayment(),
    };
    http.expectOne({ method: 'POST', url: '/api/v1/sessions/s-1/advance' }).flush(response);
    await render();

    const timeline = element.querySelector('[data-testid="timeline"]')!;
    expect(timeline.textContent).toContain('Repayment history was requested');
    expect(timeline.textContent).toContain(
      'It was expected to tell the most about the risk for its price.',
    );
    expect(timeline.textContent).not.toContain('bits');
    expect(element.querySelector('[data-testid="decision-log"]')?.textContent).toContain(
      '0.0593 bits',
    );
    const decisionTable = element.querySelector('[data-testid="decision"]')!;
    expect(decisionTable.textContent).toContain('0.0703');
    expect(decisionTable.querySelector('tr.selected')?.textContent).toContain('Repayment history');
    expect(
      element.querySelector('[data-testid="group-REPAYMENT_HISTORY"] dl')?.textContent,
    ).toContain('Repayment status, latest month');
    expect(element.querySelector('[data-testid="group-BILLING_HISTORY"]')?.textContent).toContain(
      'not acquired',
    );
    expect(element.querySelector('[data-testid="probability"]')?.textContent?.trim()).toBe('14.6%');
  });

  it('runs to the end with one request per decision and says in plain words why it stopped', async () => {
    await open(session());

    button('run').click();
    http.expectOne('/api/v1/sessions/s-1/advance').flush({
      outcome: 'ACQUIRED',
      decisionReason: 'acquire',
      decision: decision('ACQUIRE', 'REPAYMENT_HISTORY'),
      step: repaymentStep(),
      session: afterRepayment(),
    });
    await settle();
    http.expectOne('/api/v1/sessions/s-1/advance').flush({
      outcome: 'STOPPED',
      decisionReason: STOP_EXPLANATION,
      decision: decision('STOP', null, ['REPAYMENT_HISTORY']),
      step: null,
      session: stopped(),
    });
    await render();

    const timeline = element.querySelector('[data-testid="timeline"]')!;
    expect(timeline.textContent).toContain('Stopped: Further information was not worth its price');
    expect(timeline.textContent).toContain(
      'No remaining provider was expected to be worth its price.',
    );
    expect(element.querySelector('[data-testid="decision-log"]')?.textContent).toContain(
      STOP_EXPLANATION,
    );
    expect(element.querySelector('[data-testid="status"]')?.textContent?.trim()).toBe('Finished');
    // A finished assessment has nothing left to do: the actions are gone.
    expect(button('next')).toBeNull();
    expect(button('run')).toBeNull();
    expect(element.querySelector('[data-testid="cost"]')?.textContent?.trim()).toBe('1 unit');
  });

  it('shows the error of the backend', async () => {
    await harness.navigateByUrl('/assessments/s-1');
    element = harness.routeNativeElement!;
    http
      .expectOne('/api/v1/providers')
      .flush({ scenarioVersion: 'default-v1', providers: PROVIDERS });
    http.expectOne('/api/v1/scenarios').flush(SCENARIOS);
    http
      .expectOne('/api/v1/sessions/s-1')
      .flush(
        { error: 'SESSION_NOT_FOUND', message: 'No session s-1' },
        { status: 404, statusText: 'Not Found' },
      );
    await render();

    expect(element.querySelector('[role="alert"]')?.textContent).toContain('SESSION_NOT_FOUND');
  });

  it('marks a timed-out provider as failed and reopens with the stored decision', async () => {
    const timedOut: StepView = {
      ...repaymentStep(),
      status: 'FAILED',
      failureType: 'TIMEOUT',
      failureReason: 'Simulated timeout: no response within 1000 ms',
      acquiredFeatures: null,
      chargedCost: 0,
      simulatedLatencyMs: 1000,
      predictionSequenceNumber: null,
    };
    await open(
      session({
        providers: IDS.map((id) =>
          characteristics(
            id,
            id === 'REPAYMENT_HISTORY'
              ? { timeoutMs: 1000, latencyJitterMs: 800, latencyMs: 600 }
              : {},
          ),
        ),
        steps: [timedOut],
        remainingProviders: ['BILLING_HISTORY', 'PAYMENT_HISTORY'],
        accumulatedSimulatedMs: 1000,
      }),
    );

    const repayment = element.querySelector('[data-testid="group-REPAYMENT_HISTORY"]')!;
    expect(repayment.textContent).toContain('Failed');
    expect(repayment.textContent).toContain('Simulated timeout: no response within 1000 ms');
    expect(element.querySelector('[data-testid="timeline"]')?.textContent).toContain(
      'Timed out · nothing acquired',
    );
    expect(element.querySelector('[data-testid="decision"]')?.textContent).toContain(
      'Repayment history',
    );
  });
});

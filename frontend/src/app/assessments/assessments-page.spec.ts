import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { SessionListResponse, SessionSummary } from '../api/models';
import { AssessmentsPage } from './assessments-page';

function summary(id: string, overrides: Partial<SessionSummary> = {}): SessionSummary {
  return {
    id,
    recordId: '4',
    policyId: 'ADAPTIVE',
    policyKey: 'ADAPTIVE@adaptive-v1[...]',
    scenarioVersion: 'default-v1',
    status: 'COMPLETED',
    stopReason: 'INSUFFICIENT_EXPECTED_BENEFIT',
    initialProbability: 0.2564,
    latestProbability: 0.1455,
    steps: 1,
    acquiredProviders: 1,
    totalCost: 1,
    accumulatedSimulatedMs: 200,
    createdAt: '2026-12-09T15:31:00Z',
    updatedAt: '2026-12-09T15:31:01Z',
    ...overrides,
  };
}

function list(sessions: SessionSummary[]): SessionListResponse {
  return { page: 0, size: 20, total: sessions.length, sessions };
}

const POLICIES = [
  {
    id: 'ADAPTIVE',
    family: 'ADAPTIVE',
    version: 'adaptive-v1',
    description: '',
    usesValueEstimates: true,
    parameters: {},
    budget: null,
    key: 'ADAPTIVE@adaptive-v1[...]',
  },
  {
    id: 'REPAYMENT_FIRST',
    family: 'STATIC_IMPORTANCE',
    version: 's',
    description: '',
    usesValueEstimates: false,
    parameters: {},
    budget: null,
    key: 'r',
  },
];
const SCENARIOS = {
  defaultScenario: 'default-v1',
  scenarios: [
    {
      id: 'default-v1',
      displayName: 'Neutral providers',
      description: null,
      kind: 'PRESET',
      seed: 42,
      isDefault: true,
      createdAt: '2026-11-22T21:54:42Z',
      archivedAt: null,
      providers: [],
    },
  ],
};

const settle = (ms = 0) => new Promise((resolve) => setTimeout(resolve, ms));

describe('AssessmentsPage', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;
  let element: HTMLElement;

  async function render(): Promise<void> {
    await settle();
    harness.detectChanges();
    await harness.fixture.whenStable();
  }

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MATERIAL_ANIMATIONS, useValue: { animationsDisabled: true } },
        provideRouter([{ path: 'assessments', component: AssessmentsPage }]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/assessments');
    element = harness.routeNativeElement!;
    http.expectOne('/api/v1/policies').flush({ policies: POLICIES });
    http.expectOne('/api/v1/scenarios').flush(SCENARIOS);
    const first = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(first.request.params.keys()).toEqual(['page', 'size']);
    first.flush(
      list([
        summary('s-1'),
        summary('s-2', {
          scenarioVersion: 'custom-gone',
          status: 'ACTIVE',
          stopReason: null,
          policyKey: 'ADAPTIVE@adaptive-v1[old]',
        }),
      ]),
    );
    await render();
    // The deleted custom scenario is not in the catalog: its name is looked up once by its ID.
    http.expectOne('/api/v1/scenarios/custom-gone').flush({
      ...SCENARIOS.scenarios[0],
      id: 'custom-gone',
      displayName: 'Slow billing',
      kind: 'CUSTOM',
      isDefault: false,
      archivedAt: '2026-12-09T18:00:00Z',
    });
    await render();
  });

  afterEach(() => http.verify());

  it('shows scenario names, statuses in plain words and links to each assessment', () => {
    const rows = Array.from(element.querySelectorAll('tr.mat-mdc-row')).map(
      (r) => r.textContent ?? '',
    );
    expect(rows[0]).toContain('Neutral providers');
    expect(rows[0]).toContain('Finished');
    expect(rows[0]).toContain('Not worth the price');
    expect(rows[1]).toContain('Slow billing'); // a deleted custom scenario shows its name, marked as deleted
    expect(rows[1]).not.toContain('custom-gone');
    expect(element.querySelectorAll('[data-testid="deleted-scenario"]').length).toBe(1);
    expect(rows[1]).toContain('In progress');
    // Only the assessment made with other settings than the strategy has now is marked.
    expect(rows[0]).not.toContain('Earlier settings');
    expect(rows[1]).toContain('Earlier settings');
    expect(element.querySelector('[data-testid="open-s-1"]')?.getAttribute('href')).toBe(
      '/assessments/s-1',
    );
  });

  it('filters by account after typing stops, starting again from the first page', async () => {
    const input = element.querySelector('[data-testid="filter-account"]') as HTMLInputElement;
    input.value = ' 4 ';
    input.dispatchEvent(new Event('input'));
    await settle(350);
    const request = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(request.request.params.get('search')).toBe('4');
    expect(request.request.params.has('recordId')).toBe(false);
    expect(request.request.params.get('page')).toBe('0');
    expect(request.request.params.has('policyId')).toBe(false);
    request.flush(list([summary('s-1')]));
    await render();
  });

  it('filters by strategy and status', async () => {
    const page = harness.routeDebugElement!.componentInstance as unknown as {
      onPolicy(v: string): void;
      onStatus(v: string): void;
    };
    page.onPolicy('REPAYMENT_FIRST');
    const byPolicy = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(byPolicy.request.params.get('policyId')).toBe('REPAYMENT_FIRST');
    byPolicy.flush(list([]));
    page.onStatus('ACTIVE');
    const both = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(both.request.params.get('policyId')).toBe('REPAYMENT_FIRST');
    expect(both.request.params.get('status')).toBe('ACTIVE');
    both.flush(list([]));
    await render();
    expect(element.textContent).toContain('No assessment matches');
  });
});

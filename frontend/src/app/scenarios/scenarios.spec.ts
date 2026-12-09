import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { ProviderInfo, ScenarioInfo } from '../api/models';
import { ScenarioFormPage } from './scenario-form-page';
import { ScenarioPage } from './scenario-page';
import { ScenariosPage, firstSentence } from './scenarios-page';

function provider(id: string, overrides: Partial<ProviderInfo> = {}): ProviderInfo {
  return {
    id,
    description: '',
    cost: 1,
    latencyMs: 200,
    latencyJitterMs: 0,
    timeoutMs: null,
    available: true,
    failureRate: 0,
    timeoutProbability: 0,
    expectedLatencyMs: 200,
    successProbability: 1,
    suppliedFeatures: [],
    ...overrides,
  };
}

function scenario(id: string, overrides: Partial<ScenarioInfo> = {}): ScenarioInfo {
  return {
    id,
    displayName: `Name of ${id}`,
    description: `First sentence of ${id}. Second sentence.`,
    kind: 'PRESET',
    seed: 42,
    isDefault: false,
    createdAt: '2026-11-22T21:54:42Z',
    archivedAt: null,
    providers: [
      provider('REPAYMENT_HISTORY', { cost: 10 }),
      provider('BILLING_HISTORY', { failureRate: 0.3, successProbability: 0.7 }),
    ],
    ...overrides,
  };
}

const settle = (ms = 0) => new Promise((resolve) => setTimeout(resolve, ms));

describe('Scenarios', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MATERIAL_ANIMATIONS, useValue: { animationsDisabled: true } },
        provideRouter([
          { path: 'scenarios', component: ScenariosPage },
          { path: 'scenarios/new', component: ScenarioFormPage },
          { path: 'scenarios/:id', component: ScenarioPage },
        ]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => http.verify());

  /** The catalog, which the detail page and the form load to name scenarios mentioned in descriptions. */
  function catalog(): void {
    http
      .expectOne((r) => r.method === 'GET' && r.url === '/api/v1/scenarios')
      .flush({ defaultScenario: 'default-v1', scenarios: [scenario('default-v1')] });
  }

  async function render(): Promise<HTMLElement> {
    await settle();
    harness.detectChanges();
    await harness.fixture.whenStable();
    return harness.routeNativeElement!;
  }

  it('summarizes a description by its first sentence', () => {
    expect(firstSentence('Costs 5. Everything else as before.')).toBe('Costs 5.');
    expect(firstSentence('No full stop')).toBe('No full stop');
    expect(firstSentence(null)).toBe('');
  });

  it('lists custom scenarios first, newest first, then the presets by category', async () => {
    await harness.navigateByUrl('/scenarios');
    http.expectOne('/api/v1/scenarios').flush({
      defaultScenario: 'default-v1',
      scenarios: [
        scenario('default-v1', { isDefault: true }),
        scenario('repayment-latency-1000-v1'),
        scenario('custom-old', { kind: 'CUSTOM', createdAt: '2026-12-01T10:00:00Z' }),
        scenario('custom-new', { kind: 'CUSTOM', createdAt: '2026-12-09T10:00:00Z' }),
      ],
    });
    const element = await render();
    const rows = Array.from(element.querySelectorAll('tr.mat-mdc-row')).map(
      (r) => r.textContent ?? '',
    );
    expect(rows.length).toBe(4);
    expect(rows[0]).toContain('Name of custom-new');
    expect(rows[0]).toContain('Custom');
    expect(rows[1]).toContain('Name of custom-old');
    expect(rows[2]).toContain('Default');
    expect(rows[2]).toContain('Original');
    expect(rows[2]).toContain('Preset');
    // Other scenarios are named, not referred to by ID.
    expect(rows[2]).toContain('First sentence of “Name of default-v1”.');
    expect(rows[2]).not.toContain('Second sentence');
    expect(rows[3]).toContain('Latency');
  });

  it('shows a preset with derived values and no delete action', async () => {
    await harness.navigateByUrl('/scenarios/default-v1');
    http.expectOne('/api/v1/scenarios/default-v1').flush(scenario('default-v1'));
    catalog();
    const element = await render();
    expect(element.querySelector('[data-testid="kind"]')?.textContent).toContain('Preset');
    expect(element.querySelector('[data-testid="delete"]')).toBeNull();
    expect(element.querySelector('[data-testid="duplicate"]')?.getAttribute('href')).toBe(
      '/scenarios/new?from=default-v1',
    );
    const table = element.querySelector('[data-testid="providers"]')!.textContent!;
    expect(table).toContain('Repayment history');
    expect(table).toContain('70%');
  });

  it('deletes a custom scenario only after confirmation and returns to the list', async () => {
    await harness.navigateByUrl('/scenarios/custom-1');
    http.expectOne('/api/v1/scenarios/custom-1').flush(scenario('custom-1', { kind: 'CUSTOM' }));
    catalog();
    const element = await render();
    (element.querySelector('[data-testid="delete"]') as HTMLButtonElement).click();
    await render();
    const dialog = document.querySelector('mat-dialog-container')!;
    expect(dialog.textContent).toContain('kept unchanged');
    (dialog.querySelector('[data-testid="confirm-delete"]') as HTMLButtonElement).click();
    await render();
    const request = http.expectOne('/api/v1/scenarios/custom-1');
    expect(request.request.method).toBe('DELETE');
    request.flush(null, { status: 204, statusText: 'No Content' });
    await render();
    expect(TestBed.inject(Router).url).toBe('/scenarios');
    http.expectOne('/api/v1/scenarios').flush({ defaultScenario: 'default-v1', scenarios: [] });
  });

  it('shows no derived values for an unavailable provider, which is never called', async () => {
    await harness.navigateByUrl('/scenarios/only-billing-v1');
    http.expectOne('/api/v1/scenarios/only-billing-v1').flush(
      scenario('only-billing-v1', {
        providers: [
          provider('REPAYMENT_HISTORY', { available: false }),
          provider('BILLING_HISTORY'),
        ],
      }),
    );
    catalog();
    const element = await render();
    const rows = Array.from(element.querySelectorAll('[data-testid="providers"] tbody tr'));
    expect(rows[0].textContent).toContain('Never called: unavailable');
    expect(rows[0].textContent).not.toContain('100%');
    expect(rows[1].textContent).toContain('100%');
  });

  it('filters the list by category', async () => {
    await harness.navigateByUrl('/scenarios');
    http.expectOne('/api/v1/scenarios').flush({
      defaultScenario: 'default-v1',
      scenarios: [
        scenario('default-v1'),
        scenario('repayment-latency-1000-v1'),
        scenario('payment-cost-5-v1'),
      ],
    });
    const element = await render();
    const page = harness.routeDebugElement!.componentInstance as unknown as {
      category: { set(v: string): void };
    };
    page.category.set('Latency');
    await render();
    const rows = Array.from(element.querySelectorAll('tr.mat-mdc-row')).map(
      (r) => r.textContent ?? '',
    );
    expect(rows.length).toBe(1);
    expect(rows[0]).toContain('Name of repayment-latency-1000-v1');
  });

  it('marks a deleted scenario and offers no actions', async () => {
    await harness.navigateByUrl('/scenarios/custom-2');
    http
      .expectOne('/api/v1/scenarios/custom-2')
      .flush(scenario('custom-2', { kind: 'CUSTOM', archivedAt: '2026-12-01T10:00:00Z' }));
    catalog();
    const element = await render();
    expect(element.querySelector('[data-testid="deleted"]')?.textContent).toContain('Deleted');
    expect(element.querySelector('[data-testid="delete"]')).toBeNull();
    expect(element.querySelector('[data-testid="duplicate"]')).toBeNull();
  });

  it('duplicates a scenario: starts from its settings and sends every provider with the failure rate as a share', async () => {
    await harness.navigateByUrl('/scenarios/new?from=default-v1');
    http.expectOne('/api/v1/scenarios/default-v1').flush(scenario('default-v1'));
    catalog();
    const element = await render();
    expect(element.querySelector('[data-testid="source"]')?.textContent).toContain(
      'Name of default-v1',
    );
    const name = element.querySelector('[data-testid="name"]') as HTMLInputElement;
    expect(name.value).toBe('Copy of Name of default-v1');

    const cost = element.querySelector(
      '[data-testid="provider-BILLING_HISTORY"] [data-testid="cost"]',
    ) as HTMLInputElement;
    cost.value = '2.5';
    cost.dispatchEvent(new Event('input'));
    (element.querySelector('[data-testid="save"]') as HTMLButtonElement).click();
    await render();

    const request = http.expectOne('/api/v1/scenarios');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      displayName: 'Copy of Name of default-v1',
      // The copied description names other scenarios instead of using their IDs.
      description: 'First sentence of “Name of default-v1”. Second sentence.',
      seed: 42,
      providers: {
        REPAYMENT_HISTORY: {
          available: true,
          cost: 10,
          latencyMs: 200,
          latencyJitterMs: 0,
          timeoutMs: null,
          failureRate: 0,
        },
        BILLING_HISTORY: {
          available: true,
          cost: 2.5,
          latencyMs: 200,
          latencyJitterMs: 0,
          timeoutMs: null,
          failureRate: 0.3,
        },
      },
    });
    request.flush(scenario('custom-9', { kind: 'CUSTOM' }), { status: 201, statusText: 'Created' });
    await render();
    expect(TestBed.inject(Router).url).toBe('/scenarios/custom-9');
    http.expectOne('/api/v1/scenarios/custom-9').flush(scenario('custom-9', { kind: 'CUSTOM' }));
    catalog();
  });

  it('does not send an invalid form and shows the backend message when it refuses', async () => {
    await harness.navigateByUrl('/scenarios/new');
    http
      .expectOne('/api/v1/scenarios')
      .flush({ defaultScenario: 'default-v1', scenarios: [scenario('default-v1')] });
    const element = await render();
    expect((element.querySelector('[data-testid="name"]') as HTMLInputElement).value).toBe('');

    (element.querySelector('[data-testid="save"]') as HTMLButtonElement).click();
    await render();
    http.expectNone('/api/v1/scenarios');
    expect(element.textContent).toContain('A name is required');

    const name = element.querySelector('[data-testid="name"]') as HTMLInputElement;
    name.value = 'Slow billing';
    name.dispatchEvent(new Event('input'));
    (element.querySelector('[data-testid="save"]') as HTMLButtonElement).click();
    await render();
    http
      .expectOne((r) => r.method === 'POST' && r.url === '/api/v1/scenarios')
      .flush(
        { error: 'INVALID_SCENARIO', message: 'BILLING_HISTORY: cost must be at most 1000000' },
        { status: 400, statusText: 'Bad Request' },
      );
    await render();
    expect(element.querySelector('[data-testid="form-error"]')?.textContent).toContain(
      'cost must be at most',
    );
    expect(TestBed.inject(Router).url).toBe('/scenarios/new');
  });
});

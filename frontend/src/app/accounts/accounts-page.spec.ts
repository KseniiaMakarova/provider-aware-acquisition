import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { RecordsResponse } from '../api/models';
import { AccountsPage } from './accounts-page';

@Component({ template: 'assessment' })
class AssessmentStub {}

function page(n: number, total = 45, search = ''): RecordsResponse {
  const ids = Array.from({ length: 3 }, (_, i) => `${n * 100 + i + 1}${search}`);
  return {
    split: 'validation',
    page: n,
    size: 20,
    total,
    records: ids.map((id) => ({ recordId: id, initialFeatures: { LIMIT_BAL: 50000, BILL_AMT1: 46990, PAY_AMT1: 2000 } })),
  };
}

const POLICIES = [
  { id: 'ADAPTIVE', family: 'ADAPTIVE', version: 'adaptive-v1', description: 'Adaptive policy', usesValueEstimates: true, parameters: {}, budget: null, key: 'a' },
  { id: 'REPAYMENT_FIRST', family: 'STATIC_IMPORTANCE', version: 's-v1', description: 'Repayment first', usesValueEstimates: false, parameters: {}, budget: null, key: 'r' },
];
const SCENARIOS = {
  defaultScenario: 'default-v1',
  scenarios: [
    {
      id: 'default-v1', displayName: 'Neutral providers', description: 'Every provider costs 1', kind: 'PRESET', seed: 42,
      isDefault: true, createdAt: '2026-11-22T21:54:42Z', archivedAt: null,
      providers: [{ id: 'REPAYMENT_HISTORY', description: '', cost: 1, latencyMs: 200, latencyJitterMs: 0, timeoutMs: null,
        available: true, failureRate: 0, timeoutProbability: 0, expectedLatencyMs: 200, successProbability: 1, suppliedFeatures: [] }],
    },
  ],
};

const settle = (ms = 0) => new Promise((resolve) => setTimeout(resolve, ms));

describe('AccountsPage', () => {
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
        provideRouter([
          { path: 'accounts', component: AccountsPage },
          { path: 'assessments/:id', component: AssessmentStub },
        ]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/accounts');
    element = harness.routeNativeElement!;
    const first = http.expectOne((r) => r.url === '/api/v1/records');
    expect(first.request.params.get('page')).toBe('0');
    expect(first.request.params.get('size')).toBe('15');
    expect(first.request.params.has('search')).toBe(false);
    first.flush(page(0));
    await render();
  });

  afterEach(() => http.verify());

  it('lists accounts with their initial information only, without any risk column', () => {
    const headers = Array.from(element.querySelectorAll('th')).map((h) => h.textContent?.trim());
    expect(headers).toEqual(['Account', 'Credit limit', 'Latest bill', 'Latest payment', 'Action']);
    expect(element.querySelector('table')?.textContent).not.toMatch(/probab|risk|default/i);
    expect(element.querySelectorAll('tr.mat-mdc-row').length).toBe(3);
    expect(element.textContent).toContain('50,000');
  });

  it('searches by account ID after typing stops, starting again from the first page', async () => {
    const input = element.querySelector('[data-testid="search"]') as HTMLInputElement;
    input.value = '12';
    input.dispatchEvent(new Event('input'));
    await settle(350);
    const request = http.expectOne((r) => r.url === '/api/v1/records');
    expect(request.request.params.get('search')).toBe('12');
    expect(request.request.params.get('page')).toBe('0');
    request.flush(page(0, 2, '12'));
    await render();
    expect(element.textContent).toContain('112');
  });

  it('starts an assessment with the chosen defaults and opens it', async () => {
    (element.querySelector('[data-testid="start-1"]') as HTMLButtonElement).click();
    await render();
    http.expectOne('/api/v1/policies').flush({ policies: POLICIES });
    http.expectOne('/api/v1/scenarios').flush(SCENARIOS);
    await render();

    const dialog = document.querySelector('mat-dialog-container')!;
    expect(dialog.textContent).toContain('Assess account 1');
    expect(dialog.textContent).toContain('Adaptive (provider-aware)');
    expect(dialog.textContent).toContain('Neutral providers');
    (dialog.querySelector('[data-testid="start"]') as HTMLButtonElement).click();
    const create = http.expectOne({ method: 'POST', url: '/api/v1/sessions' });
    expect(create.request.body).toEqual({ recordId: '1', policyId: 'ADAPTIVE', scenarioId: 'default-v1' });
    create.flush({ sessionId: 's-9' });
    await render();
    await settle(50);

    expect(TestBed.inject(Router).url).toBe('/assessments/s-9');
  });
});

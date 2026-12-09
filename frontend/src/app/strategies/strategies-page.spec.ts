import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { PolicyInfo } from '../api/models';
import { StrategiesPage } from './strategies-page';

function policy(id: string, overrides: Partial<PolicyInfo> = {}): PolicyInfo {
  return {
    id,
    family: id,
    version: 'v1',
    description: `${id} description`,
    usesValueEstimates: false,
    parameters: {},
    budget: null,
    key: `${id}@v1`,
    ...overrides,
  };
}

describe('StrategiesPage', () => {
  it('groups the presets by role and explains parameters, budgets and stop rules in plain words', async () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(StrategiesPage);
    http.expectOne('/api/v1/policies').flush({
      policies: [
        policy('ADAPTIVE', {
          usesValueEstimates: true,
          parameters: { costWeightBitsPerUnit: 0.005, sampleSize: 200 },
        }),
        policy('REPAYMENT_FIRST', {
          family: 'STATIC_IMPORTANCE',
          parameters: { order: ['REPAYMENT_HISTORY', 'PAYMENT_HISTORY'] },
          budget: { maxAttempts: 1, maxCost: null, maxSimulatedMs: null },
        }),
        policy('INITIAL_ONLY'),
      ],
      families: [],
    });
    await fixture.whenStable();
    const element: HTMLElement = fixture.nativeElement;

    const titles = Array.from(element.querySelectorAll('h2')).map((h) => h.textContent?.trim());
    expect(titles).toEqual(['Proposed strategy', 'Baselines', 'Reference points']);

    const adaptive = element.querySelector('[data-testid="strategy-ADAPTIVE"]')!.textContent!;
    expect(adaptive).toContain('Adaptive (provider-aware)');
    expect(adaptive).toContain('Price of cost (bits per unit)');
    expect(adaptive).toContain('Estimation sample (K records)');
    expect(adaptive).toContain('worth its price, or when none is left');
    expect(adaptive).toContain('Yes, from the ML service');

    const repayment = element.querySelector(
      '[data-testid="strategy-REPAYMENT_FIRST"]',
    )!.textContent!;
    expect(repayment).toContain('Repayment history → Payment history');
    expect(repayment).toContain('At most 1 provider call');
    expect(repayment).toContain('At the end of its order');
    expect(repayment).toContain('Or earlier, when its budget is used up.');
    expect(element.querySelector('[data-testid="strategy-ADAPTIVE"]')?.textContent).not.toContain(
      'budget',
    );

    expect(element.querySelector('[data-testid="strategy-INITIAL_ONLY"]')?.textContent).toContain(
      'never calls a provider',
    );
    http.verify();
  });
});

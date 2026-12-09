import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { SystemInfo } from '../api/models';
import { OverviewPage } from './overview-page';

const SYSTEM: SystemInfo = {
  split: 'validation',
  records: 4500,
  featureConfigVersion: 'fg-2',
  modelService: {
    available: true,
    modelVersion: 'mask-hgb-fg-2-d17dd85b',
    featureConfigVersion: 'fg-2',
    valueReferenceVersion: 'ref-fg-2-60c26635',
  },
};

describe('OverviewPage', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function render(system: SystemInfo): Promise<HTMLElement> {
    const fixture = TestBed.createComponent(OverviewPage);
    http.expectOne('/api/v1/system').flush(system);
    http.expectOne('/api/v1/scenarios').flush({ defaultScenario: 'default-v1', scenarios: [] });
    http.expectOne('/api/v1/policies').flush({ policies: [], families: [] });
    const sessions = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(sessions.request.params.get('size')).toBe('5');
    sessions.flush({ page: 0, size: 5, total: 0, sessions: [] });
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  it('shows the served data, the loaded versions, no assessments yet and the way to the study', async () => {
    const element = await render(SYSTEM);
    expect(element.querySelector('[data-testid="served-data"]')?.textContent).toContain(
      'Validation data',
    );
    expect(element.querySelector('[data-testid="served-data"]')?.textContent).toContain(
      'Development',
    );
    const versions = element.querySelector('[data-testid="versions"]')!.textContent!;
    expect(versions).toContain('Available');
    expect(versions).toContain('mask-hgb-fg-2-d17dd85b');
    expect(versions).toContain('ref-fg-2-60c26635');
    expect(versions).not.toContain('Predictions will be refused');
    expect(element.textContent).toContain('No assessment yet');
    // The research results are one study, not a list of technical runs.
    expect(element.querySelector('[data-testid="study-link"] a')?.getAttribute('href')).toBe(
      '/experiments',
    );
  });

  it('warns about the test data and an unreachable ML service', async () => {
    const element = await render({
      ...SYSTEM,
      split: 'test',
      modelService: {
        available: false,
        modelVersion: null,
        featureConfigVersion: null,
        valueReferenceVersion: null,
      },
    });
    expect(element.querySelector('[data-testid="served-data"]')?.textContent).toContain(
      'Final evaluation',
    );
    expect(element.querySelector('[data-testid="versions"]')?.textContent).toContain(
      'Not reachable',
    );
  });

  it('warns when the ML service uses another feature configuration', async () => {
    const element = await render({
      ...SYSTEM,
      modelService: { ...SYSTEM.modelService, featureConfigVersion: 'fg-1' },
    });
    expect(element.querySelector('[data-testid="versions"]')?.textContent).toContain(
      'Predictions will be refused',
    );
  });
});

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

  async function render(
    system: SystemInfo,
    experiments: 'ok' | 'error' = 'ok',
  ): Promise<HTMLElement> {
    const fixture = TestBed.createComponent(OverviewPage);
    http.expectOne('/api/v1/system').flush(system);
    http.expectOne('/api/v1/scenarios').flush({ defaultScenario: 'default-v1', scenarios: [] });
    http.expectOne('/api/v1/policies').flush({ policies: [], families: [] });
    const sessions = http.expectOne((r) => r.url === '/api/v1/sessions');
    expect(sessions.request.params.get('size')).toBe('5');
    sessions.flush({ page: 0, size: 5, total: 0, sessions: [] });
    const runs = http.expectOne((r) => r.url === '/api/v1/experiments');
    if (experiments === 'ok') {
      runs.flush({ experiments: [] });
    } else {
      runs.flush({ error: 'X', message: 'down' }, { status: 500, statusText: 'Error' });
    }
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  it('shows the served data, the loaded versions and empty lists', async () => {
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
    expect(element.textContent).toContain('No experiment run yet');
  });

  it('warns about the test data, an unreachable ML service and a failing experiment list', async () => {
    const element = await render(
      {
        ...SYSTEM,
        split: 'test',
        modelService: {
          available: false,
          modelVersion: null,
          featureConfigVersion: null,
          valueReferenceVersion: null,
        },
      },
      'error',
    );
    expect(element.querySelector('[data-testid="served-data"]')?.textContent).toContain(
      'Final evaluation',
    );
    expect(element.querySelector('[data-testid="versions"]')?.textContent).toContain(
      'Not reachable',
    );
    expect(element.textContent).toContain('The experiment list could not be loaded');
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

import { DatePipe, DecimalPipe, PercentPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { catchError, forkJoin, of } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { ExperimentRunInfo, ScenarioInfo, SessionSummary, SystemInfo } from '../api/models';
import { shortStopLabel, strategyLabel } from '../shared/labels';
import { ScenarioNames } from '../shared/scenario-names';

const RUN_STATUSES: Record<ExperimentRunInfo['status'], { label: string; badge: string }> = {
  QUEUED: { label: 'Queued', badge: 'info' },
  RUNNING: { label: 'Running', badge: 'info' },
  COMPLETED: { label: 'Completed', badge: 'ok' },
  CANCELLED: { label: 'Cancelled', badge: '' },
  FAILED: { label: 'Failed', badge: 'bad' },
};

/** The start page: what the system does, what it serves (split and versions) and the latest work. */
@Component({
  selector: 'app-overview-page',
  imports: [DatePipe, DecimalPipe, PercentPipe, RouterLink],
  templateUrl: './overview-page.html',
  styleUrl: './overview-page.css',
})
export class OverviewPage {
  protected readonly strategyLabel = strategyLabel;
  protected readonly shortStopLabel = shortStopLabel;
  protected readonly runStatuses = RUN_STATUSES;

  protected readonly system = signal<SystemInfo | null>(null);
  protected readonly scenarios = signal<ScenarioInfo[]>([]);
  protected readonly strategies = signal(0);
  protected readonly assessments = signal<SessionSummary[]>([]);
  protected readonly assessmentTotal = signal(0);
  protected readonly experiments = signal<ExperimentRunInfo[] | null>(null);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  /** The backend and the ML service must use the same feature configuration. */
  protected readonly featureMismatch = computed(() => {
    const s = this.system();
    return (
      !!s?.modelService.available && s.modelService.featureConfigVersion !== s.featureConfigVersion
    );
  });

  private readonly api = inject(AcquisitionApi);
  /** Names of the scenarios in the latest assessments, including deleted custom ones. */
  protected readonly names = new ScenarioNames(this.api);

  constructor() {
    const api = this.api;
    forkJoin({
      system: api.system(),
      scenarios: api.scenarios(),
      policies: api.policies(),
      sessions: api.sessions(0, 5),
      // The overview still opens if the experiment list cannot be loaded.
      experiments: api.experiments(5).pipe(catchError(() => of(null))),
    })
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: (r) => {
          this.system.set(r.system);
          this.scenarios.set(r.scenarios.scenarios);
          this.names.addCatalog(r.scenarios.scenarios);
          this.names.resolve(r.sessions.sessions.map((s) => s.scenarioVersion));
          this.strategies.set(r.policies.length);
          this.assessments.set(r.sessions.sessions);
          this.assessmentTotal.set(r.sessions.total);
          this.experiments.set(r.experiments);
          this.loading.set(false);
        },
        error: (e) => {
          this.loading.set(false);
          this.error.set(errorMessage(e));
        },
      });
  }

  protected customScenarios(): number {
    return this.scenarios().filter((s) => s.kind === 'CUSTOM').length;
  }
}

import { DecimalPipe, JsonPipe, PercentPipe } from '@angular/common';
import { Component, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatExpansionModule } from '@angular/material/expansion';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom, forkJoin } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { DecisionDetails, ProviderInfo, ScenarioInfo, Session } from '../api/models';
import { featureLabel, providerLabel, stopReasonLabel, strategyLabel } from '../shared/labels';
import { ScenarioNames } from '../shared/scenario-names';
import { initialFeatures, predictionRows, providerGroups, timeline } from '../shared/session-view';

/** Upper limit for "Run to end"; every configured provider can be attempted at most once. */
const MAX_AUTOMATIC_STEPS = 10;

/**
 * One assessment (an acquisition session): a business view of the decisions, the estimated risk,
 * the providers and the resources used, and the technical details on request. Hidden values are never
 * available here: the page shows only what the API returns, which is the acquired information.
 */
@Component({
  selector: 'app-assessment-page',
  imports: [DecimalPipe, JsonPipe, PercentPipe, MatButtonModule, MatExpansionModule, RouterLink],
  templateUrl: './assessment-page.html',
  styleUrl: './assessment-page.css',
})
export class AssessmentPage {
  private readonly api = inject(AcquisitionApi);
  private readonly route = inject(ActivatedRoute);

  protected readonly providerLabel = providerLabel;
  protected readonly featureLabel = featureLabel;
  protected readonly strategyLabel = strategyLabel;
  protected readonly stopReasonLabel = stopReasonLabel;

  protected readonly session = signal<Session | null>(null);
  /** The decision of the last /advance, or the stored decision when a session is opened. */
  protected readonly decision = signal<DecisionDetails | null>(null);
  protected readonly providerInfo = signal<ProviderInfo[]>([]);
  protected readonly scenarios = signal<ScenarioInfo[]>([]);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly active = computed(() => this.session()?.status === 'ACTIVE');
  /** The scenario's name, also when it is a custom scenario deleted since. */
  protected readonly names = new ScenarioNames(this.api);
  private readonly catalogLoaded = signal(false);
  protected readonly scenarioName = computed(() => {
    const s = this.session();
    return s ? this.names.name(s.scenarioVersion) : '';
  });
  protected readonly scenarioDeleted = computed(() => {
    const s = this.session();
    return !!s && this.names.deleted(s.scenarioVersion);
  });
  protected readonly initial = computed(() => {
    const s = this.session();
    return s ? initialFeatures(s, this.providerInfo()) : [];
  });
  protected readonly groups = computed(() => {
    const s = this.session();
    return s ? providerGroups(s, this.providerInfo()) : [];
  });
  protected readonly predictions = computed(() => {
    const s = this.session();
    return s ? predictionRows(s) : [];
  });
  protected readonly timeline = computed(() => {
    const s = this.session();
    return s ? timeline(s) : [];
  });

  constructor() {
    forkJoin({ providers: this.api.providers(), scenarios: this.api.scenarios() })
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: ({ providers, scenarios }) => {
          this.providerInfo.set(providers);
          this.scenarios.set(scenarios.scenarios);
          this.names.addCatalog(scenarios.scenarios);
          this.catalogLoaded.set(true);
        },
        error: (e) => this.error.set(errorMessage(e)),
      });
    effect(() => {
      const s = this.session();
      if (s && this.catalogLoaded()) {
        this.names.resolve([s.scenarioVersion]);
      }
    });
    this.route.paramMap.pipe(takeUntilDestroyed()).subscribe((params) => {
      const id = params.get('id');
      if (id) {
        void this.open(id);
      }
    });
  }

  protected async next(): Promise<void> {
    await this.run(() => this.advanceOnce());
  }

  /** Advances until the strategy stops; each request is still one decision of the strategy. */
  protected async runToEnd(): Promise<void> {
    await this.run(async () => {
      for (let i = 0; i < MAX_AUTOMATIC_STEPS && this.active(); i++) {
        await this.advanceOnce();
      }
    });
  }

  private async open(sessionId: string): Promise<void> {
    await this.run(async () => {
      const session = await firstValueFrom(this.api.session(sessionId));
      this.session.set(session);
      this.decision.set(session.stopDecision ?? session.steps.at(-1)?.decisionDetails ?? null);
    });
  }

  private async advanceOnce(): Promise<void> {
    const current = this.session();
    if (!current || current.status !== 'ACTIVE') {
      return;
    }
    const response = await firstValueFrom(this.api.advance(current.sessionId));
    this.session.set(response.session);
    this.decision.set(response.decision);
  }

  private async run(action: () => Promise<void>): Promise<void> {
    this.busy.set(true);
    this.error.set(null);
    try {
      await action();
    } catch (e) {
      this.error.set(errorMessage(e));
    } finally {
      this.busy.set(false);
    }
  }
}

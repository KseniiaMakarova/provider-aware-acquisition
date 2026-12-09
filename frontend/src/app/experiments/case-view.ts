import { DecimalPipe, PercentPipe } from '@angular/common';
import { Component, computed, inject, input, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { ExperimentRunInfo, UnitResult } from '../api/models';
import { providerLabel, shortStopLabel } from '../shared/labels';
import { ConfigRow } from './run-view';

/**
 * One account in one scenario of a run, across every configuration: the estimate before and after, the providers
 * called with their outcomes, cost, time and why it stopped. Probabilities only, never values or labels.
 */
@Component({
  selector: 'app-case-view',
  imports: [DecimalPipe, PercentPipe, MatButtonModule, MatFormFieldModule, MatInputModule],
  templateUrl: './case-view.html',
  styleUrl: './case-view.css',
})
export class CaseView {
  private readonly api = inject(AcquisitionApi);

  readonly run = input.required<ExperimentRunInfo>();
  readonly scenarioIndex = input.required<number>();
  /** The run's configurations, in display order, with their labels and roles. */
  readonly rows = input.required<ConfigRow[]>();

  protected readonly providerLabel = providerLabel;
  protected readonly shortStopLabel = shortStopLabel;
  protected readonly account = signal('');
  protected readonly results = signal<UnitResult[] | null>(null);
  protected readonly shownFor = signal<{ account: string; scenario: number } | null>(null);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);

  /** The units in the order of the configurations; replicates of one configuration together. */
  protected readonly lines = computed(() => {
    const results = this.results() ?? [];
    return this.rows().flatMap((row) =>
      results
        .filter((u) => u.policyIndex === row.policy.index)
        .sort((a, b) => a.replicate - b.replicate)
        .map((u, i, all) => ({ row, unit: u, replicate: all.length > 1 ? u.replicate : null })),
    );
  });

  /** Results shown belong to another scenario than the one selected now. */
  protected readonly stale = computed(() => {
    const shown = this.shownFor();
    return shown !== null && shown.scenario !== this.scenarioIndex();
  });

  protected show(): void {
    const account = this.account().trim();
    if (!account) {
      return;
    }
    const scenario = this.scenarioIndex();
    this.loading.set(true);
    this.error.set(null);
    this.api.experimentResults(this.run().id, account, scenario).subscribe({
      next: (r) => {
        this.results.set(r.results);
        this.shownFor.set({ account, scenario });
        this.loading.set(false);
      },
      error: (e) => {
        this.loading.set(false);
        this.error.set(errorMessage(e));
      },
    });
  }

  protected outcomeSymbol(outcome: string): string {
    return outcome === 'SUCCESS' ? '✓' : outcome === 'TIMEOUT' ? '!' : '✕';
  }

  protected outcomeText(outcome: string): string {
    return outcome === 'SUCCESS' ? 'acquired' : outcome === 'TIMEOUT' ? 'timed out' : 'failed';
  }
}

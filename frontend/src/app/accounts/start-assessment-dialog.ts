import { DecimalPipe, PercentPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { firstValueFrom, forkJoin } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { PolicyInfo, ScenarioInfo } from '../api/models';
import {
  providerLabel,
  scenariosByCategory,
  strategyLabel,
  withProviderNames,
  withScenarioNames,
} from '../shared/labels';

export interface StartAssessmentData {
  recordId: string;
}

/** Choice of strategy and provider scenario for a new assessment; closes with the new session's ID. */
@Component({
  selector: 'app-start-assessment-dialog',
  imports: [DecimalPipe, PercentPipe, MatButtonModule, MatDialogModule, MatFormFieldModule, MatSelectModule],
  templateUrl: './start-assessment-dialog.html',
  styleUrl: './start-assessment-dialog.css',
})
export class StartAssessmentDialog {
  private readonly api = inject(AcquisitionApi);
  private readonly ref = inject<MatDialogRef<StartAssessmentDialog, string>>(MatDialogRef);
  protected readonly data = inject<StartAssessmentData>(MAT_DIALOG_DATA);

  protected readonly strategyLabel = strategyLabel;
  protected readonly providerLabel = providerLabel;
  protected readonly withProviderNames = withProviderNames;

  /** A scenario description with other scenarios named instead of their IDs. */
  protected scenarioText(text: string): string {
    return withScenarioNames(text, (id) => this.scenarios().find((s) => s.id === id)?.displayName);
  }
  protected readonly policies = signal<PolicyInfo[]>([]);
  protected readonly scenarios = signal<ScenarioInfo[]>([]);
  protected readonly policyId = signal('ADAPTIVE');
  protected readonly scenarioId = signal('');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly policy = computed(() => this.policies().find((p) => p.id === this.policyId()));
  protected readonly scenario = computed(() => this.scenarios().find((s) => s.id === this.scenarioId()));
  /** The scenarios by category: custom ones first (newest first), then the presets. */
  protected readonly scenarioGroups = computed(() => scenariosByCategory(this.scenarios()));

  constructor() {
    forkJoin({ policies: this.api.policies(), scenarios: this.api.scenarios() })
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: ({ policies, scenarios }) => {
          this.policies.set(policies);
          this.scenarios.set(scenarios.scenarios);
          if (!policies.some((p) => p.id === this.policyId()) && policies.length > 0) {
            this.policyId.set(policies[0].id);
          }
          this.scenarioId.set(scenarios.defaultScenario);
        },
        error: (e) => this.error.set(errorMessage(e)),
      });
  }

  protected async start(): Promise<void> {
    this.busy.set(true);
    this.error.set(null);
    try {
      const session = await firstValueFrom(
        this.api.createSession({ recordId: this.data.recordId, policyId: this.policyId(), scenarioId: this.scenarioId() }),
      );
      this.ref.close(session.sessionId);
    } catch (e) {
      this.error.set(errorMessage(e));
    } finally {
      this.busy.set(false);
    }
  }
}

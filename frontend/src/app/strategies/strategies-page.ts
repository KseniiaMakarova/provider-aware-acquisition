import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { PolicyInfo } from '../api/models';
import {
  budgetText,
  parameterLabel,
  parameterValue,
  stopRule,
  withProviderNames,
  strategyLabel,
  strategyRole,
} from '../shared/labels';

const ROLES = [
  {
    role: 'Proposed',
    title: 'Proposed strategy',
    hint: 'Weighs the expected information of each provider against its price.',
  },
  {
    role: 'Baseline',
    title: 'Baselines',
    hint: 'Simpler rules the proposed strategy is compared with.',
  },
  {
    role: 'Reference',
    title: 'Reference points',
    hint: 'The two extremes: every provider, or none.',
  },
] as const;

/** Read-only reference of the strategy presets: what each does, its parameters, budget and stop rule. */
@Component({
  selector: 'app-strategies-page',
  templateUrl: './strategies-page.html',
  styleUrl: './strategies-page.css',
})
export class StrategiesPage {
  protected readonly strategyLabel = strategyLabel;
  protected readonly stopRule = stopRule;
  protected readonly budgetText = budgetText;
  protected readonly parameterLabel = parameterLabel;
  protected readonly parameterValue = parameterValue;
  protected readonly withProviderNames = withProviderNames;

  protected readonly policies = signal<PolicyInfo[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  protected readonly sections = computed(() =>
    ROLES.map((r) => ({
      ...r,
      policies: this.policies().filter((p) => strategyRole(p.id) === r.role),
    })).filter((s) => s.policies.length > 0),
  );

  constructor() {
    inject(AcquisitionApi)
      .policies()
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: (policies) => {
          this.policies.set(policies);
          this.loading.set(false);
        },
        error: (e) => {
          this.loading.set(false);
          this.error.set(errorMessage(e));
        },
      });
  }

  protected parameters(policy: PolicyInfo): { name: string; value: unknown }[] {
    return Object.entries(policy.parameters).map(([name, value]) => ({ name, value }));
  }
}

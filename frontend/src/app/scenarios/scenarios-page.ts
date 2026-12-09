import { DatePipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { MatTableModule } from '@angular/material/table';
import { RouterLink } from '@angular/router';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { ScenarioInfo } from '../api/models';
import { scenarioGroup, scenariosByCategory, withScenarioNames } from '../shared/labels';

/** The first sentence of a description, as a short summary in the list. */
export function firstSentence(text: string | null): string {
  if (!text) {
    return '';
  }
  const end = text.search(/\.(\s|$)/);
  return end < 0 ? text : text.slice(0, end + 1);
}

/** The scenario catalog: presets and custom scenarios, by category; each opens with its provider settings. */
@Component({
  selector: 'app-scenarios-page',
  imports: [
    DatePipe,
    MatButtonModule,
    MatFormFieldModule,
    MatSelectModule,
    MatTableModule,
    RouterLink,
  ],
  templateUrl: './scenarios-page.html',
  styleUrl: './scenarios-page.css',
})
export class ScenariosPage {
  /** The first sentence of a scenario's description, with other scenarios named instead of their IDs. */
  protected summary(text: string | null): string {
    return firstSentence(
      withScenarioNames(text ?? '', (id) => this.scenarios().find((s) => s.id === id)?.displayName),
    );
  }
  protected readonly scenarioGroup = scenarioGroup;
  protected readonly columns = ['name', 'category', 'kind', 'created'];
  protected readonly scenarios = signal<ScenarioInfo[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  /** The category shown, or '' for all. */
  protected readonly category = signal('');

  /** Custom scenarios first (newest first), then the presets by category, as in the start dialog. */
  private readonly groups = computed(() => scenariosByCategory(this.scenarios()));
  protected readonly ordered = computed(() => this.groups().flatMap((g) => g.scenarios));
  /** The categories that have at least one scenario, in the list's order. */
  protected readonly categories = computed(() => this.groups().map((g) => g.name));
  protected readonly shown = computed(() =>
    this.category()
      ? this.ordered().filter((s) => scenarioGroup(s.id, s.kind) === this.category())
      : this.ordered(),
  );
  protected readonly customCount = computed(
    () => this.scenarios().filter((s) => s.kind === 'CUSTOM').length,
  );

  constructor() {
    inject(AcquisitionApi)
      .scenarios()
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: (r) => {
          this.scenarios.set(r.scenarios);
          this.loading.set(false);
        },
        error: (e) => {
          this.loading.set(false);
          this.error.set(errorMessage(e));
        },
      });
  }
}

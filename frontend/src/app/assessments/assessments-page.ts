import { DatePipe, DecimalPipe, PercentPipe } from '@angular/common';
import { Component, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatSelectModule } from '@angular/material/select';
import { MatTableModule } from '@angular/material/table';
import { RouterLink } from '@angular/router';
import { Subject, debounceTime, forkJoin } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { PolicyInfo, ScenarioInfo, SessionSummary } from '../api/models';
import { shortStopLabel, strategyLabel } from '../shared/labels';
import { ScenarioNames } from '../shared/scenario-names';

/** Status filter values of the backend: an assessment is in progress (ACTIVE) or finished (COMPLETED). */
export const STATUSES = [
  { value: 'ACTIVE', label: 'In progress' },
  { value: 'COMPLETED', label: 'Finished' },
];

/** Stored assessments, newest first, filtered by account (IDs containing the text, as on Accounts), strategy and
 * status; each opens with its history. */
@Component({
  selector: 'app-assessments-page',
  imports: [
    DatePipe,
    DecimalPipe,
    PercentPipe,
    MatFormFieldModule,
    MatInputModule,
    MatPaginatorModule,
    MatSelectModule,
    MatTableModule,
    RouterLink,
  ],
  templateUrl: './assessments-page.html',
  styleUrl: './assessments-page.css',
})
export class AssessmentsPage {
  private readonly api = inject(AcquisitionApi);
  private readonly accountInput = new Subject<string>();

  protected readonly strategyLabel = strategyLabel;
  protected readonly shortStopLabel = shortStopLabel;
  protected readonly statuses = STATUSES;
  protected readonly columns = [
    'account',
    'strategy',
    'scenario',
    'status',
    'outcome',
    'probability',
    'calls',
    'cost',
    'created',
  ];
  protected readonly sessions = signal<SessionSummary[]>([]);
  protected readonly policies = signal<PolicyInfo[]>([]);
  protected readonly scenarios = signal<ScenarioInfo[]>([]);
  protected readonly total = signal(0);
  protected readonly page = signal(0);
  protected readonly size = signal(15);
  protected readonly account = signal('');
  protected readonly policyId = signal('');
  protected readonly status = signal('');
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  /** Names of the scenarios in the list, including deleted custom ones. */
  protected readonly names = new ScenarioNames(this.api);
  private readonly catalogLoaded = signal(false);
  private readonly currentKeys = computed(() => new Map(this.policies().map((p) => [p.id, p.key])));

  /** True if the assessment ran with other settings than the strategy has now (e.g. before a calibration). */
  protected earlierSettings(s: SessionSummary): boolean {
    const current = this.currentKeys().get(s.policyId);
    return s.policyKey !== null && current !== undefined && s.policyKey !== current;
  }

  constructor() {
    forkJoin({ policies: this.api.policies(), scenarios: this.api.scenarios() })
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: ({ policies, scenarios }) => {
          this.policies.set(policies);
          this.scenarios.set(scenarios.scenarios);
          this.names.addCatalog(scenarios.scenarios);
          this.catalogLoaded.set(true);
        },
        error: (e) => this.error.set(errorMessage(e)),
      });
    this.accountInput.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((text) => {
      this.account.set(text.trim());
      this.filterChanged();
    });
    // Scenarios no longer in the catalog (deleted custom ones) are looked up by ID.
    effect(() => {
      if (this.catalogLoaded()) {
        this.names.resolve(this.sessions().map((s) => s.scenarioVersion));
      }
    });
    this.load();
  }

  protected onAccount(event: Event): void {
    this.accountInput.next((event.target as HTMLInputElement).value);
  }

  protected onPolicy(value: string): void {
    this.policyId.set(value);
    this.filterChanged();
  }

  protected onStatus(value: string): void {
    this.status.set(value);
    this.filterChanged();
  }

  protected onPage(event: PageEvent): void {
    this.page.set(event.pageIndex);
    this.size.set(event.pageSize);
    this.load();
  }

  private filterChanged(): void {
    this.page.set(0);
    this.load();
  }

  private load(): void {
    this.loading.set(true);
    const filter = { search: this.account(), policyId: this.policyId(), status: this.status() };
    this.api.sessions(this.page(), this.size(), filter).subscribe({
      next: (r) => {
        this.sessions.set(r.sessions);
        this.total.set(r.total);
        this.loading.set(false);
        this.error.set(null);
      },
      error: (e) => {
        this.loading.set(false);
        this.error.set(errorMessage(e));
      },
    });
  }
}

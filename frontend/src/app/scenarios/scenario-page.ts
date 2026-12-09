import { DatePipe, DecimalPipe, PercentPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, filter, of, switchMap } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { ScenarioInfo } from '../api/models';
import { providerLabel, scenarioGroup, withScenarioNames } from '../shared/labels';
import { DeleteScenarioDialog } from './delete-scenario-dialog';

/** One scenario with every provider's settings and derived values; custom scenarios can be deleted. */
@Component({
  selector: 'app-scenario-page',
  imports: [DatePipe, DecimalPipe, PercentPipe, MatButtonModule, RouterLink],
  templateUrl: './scenario-page.html',
  styleUrl: './scenario-page.css',
})
export class ScenarioPage {
  private readonly api = inject(AcquisitionApi);
  private readonly router = inject(Router);
  private readonly dialog = inject(MatDialog);

  protected readonly providerLabel = providerLabel;
  protected readonly scenarioGroup = scenarioGroup;
  protected readonly scenario = signal<ScenarioInfo | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  /** The catalog, to name other scenarios that a description mentions by ID. */
  private readonly catalog = signal<ScenarioInfo[]>([]);

  constructor() {
    this.api
      .scenarios()
      .pipe(
        catchError(() => of(null)),
        takeUntilDestroyed(),
      )
      .subscribe((r) => this.catalog.set(r?.scenarios ?? []));
    inject(ActivatedRoute)
      .paramMap.pipe(
        switchMap((params) => this.api.scenario(params.get('id') ?? '')),
        takeUntilDestroyed(),
      )
      .subscribe({
        next: (s) => {
          this.scenario.set(s);
          this.error.set(null);
        },
        error: (e) => this.error.set(errorMessage(e)),
      });
  }

  protected description(s: ScenarioInfo): string {
    return withScenarioNames(
      s.description ?? '',
      (id) => this.catalog().find((c) => c.id === id)?.displayName,
    );
  }

  protected remove(s: ScenarioInfo): void {
    this.dialog
      .open(DeleteScenarioDialog, {
        data: { name: s.displayName },
        width: '480px',
        maxWidth: '95vw',
      })
      .afterClosed()
      .pipe(
        filter((confirmed) => confirmed === true),
        switchMap(() => {
          this.busy.set(true);
          return this.api.deleteScenario(s.id);
        }),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          void this.router.navigate(['/scenarios']);
        },
        error: (e) => {
          this.busy.set(false);
          this.error.set(errorMessage(e));
        },
      });
  }
}

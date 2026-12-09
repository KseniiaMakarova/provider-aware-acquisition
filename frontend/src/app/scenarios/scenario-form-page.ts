import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  FormArray,
  FormControl,
  FormGroup,
  NonNullableFormBuilder,
  ReactiveFormsModule,
  Validators,
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, forkJoin, map, of, switchMap } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import { CreateScenarioRequest, ScenarioInfo } from '../api/models';
import { providerLabel, withScenarioNames } from '../shared/labels';

/** Limits of the backend's scenario validation (ScenarioInput, ScenarioCatalog, ProviderScenario). */
export const LIMITS = {
  name: 100,
  description: 1000,
  cost: 1_000_000,
  latencyMs: 3_600_000,
  jitterMs: 600_000,
};

type ProviderForm = FormGroup<{
  available: FormControl<boolean>;
  cost: FormControl<number>;
  latencyMs: FormControl<number>;
  latencyJitterMs: FormControl<number>;
  timeoutMs: FormControl<number | null>;
  failurePercent: FormControl<number>;
}>;

/**
 * Creates a custom scenario, starting from the settings of an existing one (?from=<id>, or the default scenario).
 * The backend validates again and its messages are shown as they are.
 */
@Component({
  selector: 'app-scenario-form-page',
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatCheckboxModule,
    MatFormFieldModule,
    MatInputModule,
    RouterLink,
  ],
  templateUrl: './scenario-form-page.html',
  styleUrl: './scenario-form-page.css',
})
export class ScenarioFormPage {
  private readonly api = inject(AcquisitionApi);
  private readonly router = inject(Router);
  private readonly fb = inject(NonNullableFormBuilder);

  protected readonly providerLabel = providerLabel;
  protected readonly limits = LIMITS;
  protected readonly source = signal<ScenarioInfo | null>(null);
  protected readonly duplicate = signal(false);
  protected readonly providerIds = signal<string[]>([]);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly form = this.fb.group({
    displayName: ['', [Validators.required, Validators.maxLength(LIMITS.name)]],
    description: ['', Validators.maxLength(LIMITS.description)],
    seed: [42, [Validators.required, Validators.pattern(/^-?\d+$/)]],
    providers: this.fb.array<ProviderForm>([]),
  });

  constructor() {
    inject(ActivatedRoute)
      .queryParamMap.pipe(
        map((q) => q.get('from')),
        switchMap((from) =>
          from
            ? forkJoin({
                scenario: this.api.scenario(from),
                // Only to name other scenarios in the copied description; the copy works without it.
                catalog: this.api.scenarios().pipe(catchError(() => of(null))),
              }).pipe(
                map((r) => ({
                  scenario: r.scenario,
                  duplicate: true,
                  catalog: r.catalog?.scenarios ?? [],
                })),
              )
            : this.api.scenarios().pipe(
                switchMap((r) => {
                  const fallback =
                    r.scenarios.find((s) => s.id === r.defaultScenario) ?? r.scenarios[0];
                  return of({ scenario: fallback, duplicate: false, catalog: r.scenarios });
                }),
              ),
        ),
        takeUntilDestroyed(),
      )
      .subscribe({
        next: ({ scenario, duplicate, catalog }) => this.fill(scenario, duplicate, catalog),
        error: (e) => this.error.set(errorMessage(e)),
      });
  }

  protected get providers(): FormArray<ProviderForm> {
    return this.form.controls.providers;
  }

  private fill(s: ScenarioInfo, duplicate: boolean, catalog: ScenarioInfo[]): void {
    this.source.set(s);
    this.duplicate.set(duplicate);
    this.providerIds.set(s.providers.map((p) => p.id));
    this.providers.clear();
    for (const p of s.providers) {
      this.providers.push(
        this.fb.group({
          available: [p.available],
          cost: [p.cost, [Validators.required, Validators.min(0), Validators.max(LIMITS.cost)]],
          latencyMs: [
            p.latencyMs,
            [Validators.required, Validators.min(0), Validators.max(LIMITS.latencyMs)],
          ],
          latencyJitterMs: [
            p.latencyJitterMs,
            [Validators.required, Validators.min(0), Validators.max(LIMITS.jitterMs)],
          ],
          timeoutMs: new FormControl<number | null>(p.timeoutMs, [
            Validators.min(1),
            Validators.max(LIMITS.latencyMs),
          ]),
          failurePercent: [
            Math.round(p.failureRate * 10000) / 100,
            [Validators.required, Validators.min(0), Validators.max(100)],
          ],
        }),
      );
    }
    this.form.patchValue({
      displayName: duplicate ? `Copy of ${s.displayName}`.slice(0, LIMITS.name) : '',
      // The copy is the new scenario's own text: other scenarios are named, not referred to by ID.
      description: duplicate
        ? withScenarioNames(
            s.description ?? '',
            (id) => catalog.find((c) => c.id === id)?.displayName,
          )
        : '',
      seed: s.seed,
    });
  }

  /** The request exactly as the backend expects it: one entry per provider, failure rate as a share. */
  protected request(): CreateScenarioRequest {
    const v = this.form.getRawValue();
    const providers: CreateScenarioRequest['providers'] = {};
    this.providerIds().forEach((id, i) => {
      const p = v.providers[i];
      providers[id] = {
        available: p.available,
        cost: Number(p.cost),
        latencyMs: Number(p.latencyMs),
        latencyJitterMs: Number(p.latencyJitterMs),
        timeoutMs:
          p.timeoutMs === null || (p.timeoutMs as unknown) === '' ? null : Number(p.timeoutMs),
        failureRate: Number(p.failurePercent) / 100,
      };
    });
    return {
      displayName: v.displayName.trim(),
      description: v.description.trim() || null,
      seed: Number(v.seed),
      providers,
    };
  }

  protected save(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.api.createScenario(this.request()).subscribe({
      next: (created) => void this.router.navigate(['/scenarios', created.id]),
      error: (e) => {
        this.busy.set(false);
        this.error.set(errorMessage(e));
      },
    });
  }
}

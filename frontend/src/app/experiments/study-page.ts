import { DecimalPipe } from '@angular/common';
import { Component, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatExpansionModule } from '@angular/material/expansion';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { catchError, forkJoin, map, of, switchMap } from 'rxjs';

import { AcquisitionApi, errorMessage } from '../api/acquisition-api';
import {
  ExperimentRunInfo,
  MetricDifference,
  MetricInterval,
  RunEvaluation,
  RunSummary,
} from '../api/models';
import { SCENARIO_GROUPS, scenarioGroup, withScenarioNames } from '../shared/labels';
import { ScenarioNames } from '../shared/scenario-names';
import {
  CRITERION_TEXT,
  STUDY_RUNS,
  change,
  isStudyRun,
  keyRole,
  qualityCriterion,
  signed,
} from './run-view';
import { ScenarioResults } from './scenario-results';

/** One scenario of the study: where its results are stored and the selected adaptive strategy's result. */
export interface StudyScenario {
  scenarioId: string;
  category: string;
  run: ExperimentRunInfo;
  scenarioIndex: number;
  evaluation: NonNullable<RunEvaluation['evaluation']>;
  selectedCost: MetricInterval;
  fullCost: MetricInterval;
  selectedRoc: MetricInterval;
  fullRoc: MetricInterval;
  rocDiff: MetricDifference;
  logLossDiff: MetricDifference;
  met: boolean;
  /** Repayment first in the same scenario: its quality, its cost, and the same criterion against full acquisition. */
  repayment: { roc: MetricInterval; cost: MetricInterval; met: boolean } | null;
}

/** The study's scenarios in one evaluated run, from its stored evaluation only. */
export function studyScenarios(
  run: ExperimentRunInfo,
  evaluation: RunEvaluation | null,
): StudyScenario[] {
  const ev = evaluation?.status === 'OK' ? evaluation.evaluation : undefined;
  const selected = run.policies.find((p) => keyRole(p) === 'selected');
  const full = run.policies.find((p) => keyRole(p) === 'full');
  const repaymentFirst = run.policies.find((p) => keyRole(p) === 'repayment');
  if (!ev || !selected || !full) {
    return [];
  }
  return run.scenarios.flatMap(({ index, scenario }) => {
    const metrics = (policy: number) =>
      ev.groups.find((g) => g.scenarioIndex === index && g.policyIndex === policy)?.metrics;
    const comparison = ev.comparisons.find(
      (c) =>
        c.scenarioIndex === index &&
        c.policyIndex === selected.index &&
        c.referencePolicyIndex === full.index,
    );
    const s = metrics(selected.index);
    const f = metrics(full.index);
    const criterion = comparison ? qualityCriterion(comparison.differences) : null;
    const r = repaymentFirst ? metrics(repaymentFirst.index) : undefined;
    const rComparison = repaymentFirst
      ? ev.comparisons.find(
          (c) =>
            c.scenarioIndex === index &&
            c.policyIndex === repaymentFirst.index &&
            c.referencePolicyIndex === full.index,
        )
      : undefined;
    const rCriterion = rComparison ? qualityCriterion(rComparison.differences) : null;
    if (!s?.cost || !s.rocAuc || !f?.cost || !f.rocAuc || !criterion || !comparison) {
      return [];
    }
    return [
      {
        scenarioId: scenario.version,
        category: scenarioGroup(scenario.version, 'PRESET'),
        run,
        scenarioIndex: index,
        evaluation: ev,
        selectedCost: s.cost,
        fullCost: f.cost,
        selectedRoc: s.rocAuc,
        fullRoc: f.rocAuc,
        rocDiff: comparison.differences.rocAuc!,
        logLossDiff: comparison.differences.logLoss!,
        met: criterion.met,
        repayment:
          r?.rocAuc && r.cost && rCriterion
            ? { roc: r.rocAuc, cost: r.cost, met: rCriterion.met }
            : null,
      },
    ];
  });
}

/**
 * The validation study as one result: conclusions first (quality maintained in how many scenarios, cost saved,
 * ROC-AUC), the scenarios where the criterion is not met, then any scenario's results in detail. The study's
 * eight stored runs are recognized by ID and configuration hash; their stored per-scenario results are shown
 * side by side, never averaged or combined across scenarios.
 */
@Component({
  selector: 'app-study-page',
  imports: [
    DecimalPipe,
    MatExpansionModule,
    MatFormFieldModule,
    MatSelectModule,
    RouterLink,
    ScenarioResults,
  ],
  templateUrl: './study-page.html',
  styleUrl: './study-page.css',
})
export class StudyPage {
  private readonly api = inject(AcquisitionApi);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly criterionText = CRITERION_TEXT;
  protected readonly signed = signed;
  protected readonly change = change;
  protected readonly names = new ScenarioNames(this.api);

  /** null while loading. */
  protected readonly scenarios = signal<StudyScenario[] | null>(null);
  /** Study runs present in the database whose configuration differs from the recorded one. */
  protected readonly mismatched = signal<string[]>([]);
  protected readonly error = signal<string | null>(null);
  private readonly summaries = signal(new Map<string, RunSummary>());

  private readonly query = toSignal(this.route.queryParamMap, { requireSync: true });
  protected readonly met = computed(() => this.scenarios()?.filter((s) => s.met).length ?? 0);
  protected readonly notMet = computed(() => this.scenarios()?.filter((s) => !s.met) ?? []);
  /** Whether every paired ROC-AUC interval of the scenarios not meeting the criterion lies entirely below zero. */
  protected readonly allBelowZero = computed(
    () => this.notMet().length > 0 && this.notMet().every((s) => s.rocDiff.high < 0),
  );
  /** Scenarios where repayment first is also judged by the same rule. */
  protected readonly withRepayment = computed(
    () => this.scenarios()?.filter((s) => s.repayment) ?? [],
  );
  protected readonly repaymentMet = computed(
    () => this.withRepayment().filter((s) => s.repayment!.met).length,
  );
  /** Where the adaptive strategy keeps quality and repayment first does not. */
  protected readonly adaptiveOnly = computed(() =>
    this.withRepayment().filter((s) => s.met && !s.repayment!.met),
  );
  protected readonly primary = computed(
    () => this.scenarios()?.find((s) => s.scenarioId === 'default-v1') ?? null,
  );
  protected readonly current = computed(() => {
    const all = this.scenarios() ?? [];
    const wanted = this.query().get('scenario');
    return all.find((s) => s.scenarioId === wanted) ?? this.primary() ?? all[0] ?? null;
  });
  protected readonly groups = computed(() =>
    SCENARIO_GROUPS.map((name) => ({
      name,
      scenarios: (this.scenarios() ?? []).filter((s) => s.category === name),
    })).filter((g) => g.scenarios.length > 0),
  );
  protected readonly currentSummary = computed(() => {
    const c = this.current();
    return c ? (this.summaries().get(c.run.id) ?? null) : null;
  });

  constructor() {
    this.api
      .experiments(200)
      .pipe(
        switchMap((runs) => {
          const known = runs.filter((r) => STUDY_RUNS.some((s) => s.id === r.id));
          this.mismatched.set(known.filter((r) => !isStudyRun(r)).map((r) => r.id));
          const study = known.filter((r) => isStudyRun(r) && r.evaluationStatus === 'OK');
          if (study.length === 0) {
            return of({ study, evaluations: [] as (RunEvaluation | null)[], catalog: null });
          }
          return forkJoin({
            evaluations: forkJoin(study.map((r) => this.api.experimentEvaluation(r.id))),
            catalog: this.api.scenarios().pipe(catchError(() => of(null))),
          }).pipe(map((x) => ({ study, ...x })));
        }),
        takeUntilDestroyed(),
      )
      .subscribe({
        next: ({ study, evaluations, catalog }) => {
          if (catalog) {
            this.names.addCatalog(catalog.scenarios);
          }
          const all = study.flatMap((run, i) => studyScenarios(run, evaluations[i]));
          all.sort(
            (a, b) =>
              SCENARIO_GROUPS.indexOf(a.category) - SCENARIO_GROUPS.indexOf(b.category) ||
              STUDY_RUNS.findIndex((r) => r.id === a.run.id) -
                STUDY_RUNS.findIndex((r) => r.id === b.run.id) ||
              a.scenarioIndex - b.scenarioIndex,
          );
          this.names.resolve(all.map((s) => s.scenarioId));
          this.scenarios.set(all);
        },
        error: (e) => this.error.set(errorMessage(e)),
      });

    // The operational summary of the run holding the selected scenario, loaded once per run.
    effect(() => {
      const c = this.current();
      if (c && !this.summaries().has(c.run.id)) {
        this.api.experimentSummary(c.run.id).subscribe({
          next: (s) => this.summaries.update((m) => new Map(m).set(c.run.id, s)),
          error: (e) => this.error.set(errorMessage(e)),
        });
      }
    });
  }

  protected select(scenarioId: string): void {
    void this.router.navigate([], { queryParams: { scenario: scenarioId }, replaceUrl: true });
  }

  protected scenarioDescription(s: StudyScenario): string {
    const text = s.run.scenarios[s.scenarioIndex]?.scenario.description ?? '';
    return withScenarioNames(text, (id) => this.names.known(id));
  }
}

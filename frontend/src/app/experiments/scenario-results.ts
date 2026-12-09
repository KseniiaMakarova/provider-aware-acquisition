import { DecimalPipe, KeyValue, KeyValuePipe, PercentPipe } from '@angular/common';
import { Component, computed, input, signal } from '@angular/core';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatExpansionModule } from '@angular/material/expansion';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';

import { ExperimentRunInfo, MetricName, RunEvaluation, RunSummaryGroup } from '../api/models';
import { providerLabel, shortStopLabel } from '../shared/labels';
import { CaseView } from './case-view';
import { CRITERION_TEXT, ConfigRow, buildRows, change, signed, sweep } from './run-view';
import { ChartPoint, TradeoffChart } from './tradeoff-chart';

const PROVIDERS = ['REPAYMENT_HISTORY', 'BILLING_HISTORY', 'PAYMENT_HISTORY'];

/**
 * The stored results of one scenario of one run, conclusions first: whether the selected adaptive configuration
 * maintains quality, the four key strategies, quality against cost or time, a comparison table and provider
 * behavior; all configurations, all metrics and single accounts on request. Presentation only: every value comes
 * from the run's stored evaluation and summary, and scenarios are never combined.
 */
@Component({
  selector: 'app-scenario-results',
  imports: [
    CaseView,
    DecimalPipe,
    KeyValuePipe,
    PercentPipe,
    MatButtonToggleModule,
    MatExpansionModule,
    MatSlideToggleModule,
    TradeoffChart,
  ],
  templateUrl: './scenario-results.html',
  styleUrl: './scenario-results.css',
})
export class ScenarioResults {
  readonly run = input.required<ExperimentRunInfo>();
  readonly scenarioIndex = input.required<number>();
  readonly scenarioName = input.required<string>();
  /** The stored evaluation, or null if the run has none (yet or by design). */
  readonly evaluation = input.required<RunEvaluation['evaluation'] | null>();
  readonly summaryGroups = input.required<RunSummaryGroup[]>();
  /** The operational summary is still on its way (it is computed from every stored result of the run). */
  readonly summaryLoading = input(false);

  protected readonly providers = PROVIDERS;
  protected readonly providerLabel = providerLabel;
  protected readonly shortStopLabel = shortStopLabel;
  protected readonly criterionText = CRITERION_TEXT;
  protected readonly signed = signed;
  protected readonly change = change;
  protected readonly headlineMetrics: MetricName[] = ['rocAuc', 'logLoss'];
  protected readonly qualityMetrics: MetricName[] = ['rocAuc', 'prAuc', 'logLoss', 'brier'];
  protected readonly differenceMetrics: MetricName[] = [
    'rocAuc',
    'logLoss',
    'brier',
    'cost',
    'simulatedMs',
  ];
  protected readonly byShare = (a: KeyValue<string, number>, b: KeyValue<string, number>) =>
    b.value - a.value;

  /** Mean cost per account: from the stored evaluation when there is one, otherwise from the summary. */
  protected cost(row: ConfigRow): number | null {
    return row.quality?.cost?.value ?? row.ops?.cost.mean ?? null;
  }

  /** Mean calls, failures or timeouts per account, from the same sources, formatted. */
  protected mean(row: ConfigRow, metric: 'attempts' | 'failures' | 'timeouts'): string {
    const fromSummary = {
      attempts: row.ops?.attemptsMean,
      failures: row.ops?.failuresMean,
      timeouts: row.ops?.timeoutsMean,
    };
    const value = row.quality?.[metric]?.value ?? fromSummary[metric];
    return value === undefined ? '–' : value.toFixed(2);
  }

  /** Mean simulated time per account in seconds, from the same sources. */
  protected seconds(row: ConfigRow): number | null {
    const ms = row.quality?.simulatedMs?.value ?? row.ops?.simulatedMs.mean;
    return ms === undefined ? null : ms / 1000;
  }

  protected readonly showAll = signal(false);
  protected readonly axis = signal<'cost' | 'time'>('cost');

  protected readonly allRows = computed(() =>
    buildRows(this.run(), this.scenarioIndex(), this.evaluation(), this.summaryGroups()),
  );
  protected readonly keyRows = computed(() => this.allRows().filter((r) => r.role));
  protected readonly rows = computed(() =>
    this.showAll() || this.keyRows().length === 0 ? this.allRows() : this.keyRows(),
  );
  /** The provider table has its own switch, so the comparison and the provider use can be expanded separately. */
  protected readonly showAllProviders = signal(false);
  protected readonly providerRows = computed(() =>
    this.showAllProviders() || this.keyRows().length === 0 ? this.allRows() : this.keyRows(),
  );
  /** The two folded sections, all metrics and single accounts, each have their own switch too. */
  protected readonly showAllMetrics = signal(false);
  protected readonly metricRows = computed(() =>
    this.showAllMetrics() || this.keyRows().length === 0 ? this.allRows() : this.keyRows(),
  );
  protected readonly showAllCases = signal(false);
  protected readonly caseRows = computed(() =>
    this.showAllCases() || this.keyRows().length === 0 ? this.allRows() : this.keyRows(),
  );
  protected readonly selected = computed(
    () => this.allRows().find((r) => r.role === 'selected') ?? null,
  );
  protected readonly full = computed(() => this.allRows().find((r) => r.role === 'full') ?? null);

  /** The chart's points: the key strategies, or every evaluated configuration with the sweeps. */
  protected readonly points = computed<ChartPoint[]>(() => {
    const x = this.axis() === 'cost' ? 'cost' : 'simulatedMs';
    const scale = x === 'cost' ? 1 : 1000;
    return this.rows()
      .filter((r) => r.quality?.rocAuc && r.quality?.[x])
      .map((r) => ({
        label: r.label,
        x: r.quality![x]!.value / scale,
        xLow: r.quality![x]!.low / scale,
        xHigh: r.quality![x]!.high / scale,
        y: r.quality!.rocAuc!.value,
        yLow: r.quality!.rocAuc!.low,
        yHigh: r.quality!.rocAuc!.high,
        role: r.role,
        sweep: sweep(r.policy),
      }));
  });
}

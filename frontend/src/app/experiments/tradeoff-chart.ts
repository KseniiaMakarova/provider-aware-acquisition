import { DecimalPipe } from '@angular/common';
import { Component, computed, input } from '@angular/core';

import { KeyRole } from './run-view';

/** One configuration in the chart: its quality (y) and resource use (x), with 95% intervals. */
export interface ChartPoint {
  label: string;
  x: number;
  xLow: number;
  xHigh: number;
  y: number;
  yLow: number;
  yHigh: number;
  role: KeyRole | null;
  /** Points of the same sweep are joined in the order given. */
  sweep: { id: string; label: string; order: number } | null;
}

const W = 760;
const H = 420;
const M = { top: 20, right: 24, bottom: 56, left: 72 };

interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

function box(x: number, y: number, w: number, h: number): Box {
  return { x, y, w, h };
}

function overlaps(a: Box, b: Box): boolean {
  return a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
}

/** Rounded tick values covering [low, high]. */
function ticks(low: number, high: number, count: number): number[] {
  const raw = (high - low) / count;
  const magnitude = Math.pow(10, Math.floor(Math.log10(raw)));
  const step = [1, 2, 2.5, 5, 10].map((f) => f * magnitude).find((s) => s >= raw) ?? raw;
  const start = Math.ceil(low / step) * step;
  const result: number[] = [];
  for (let v = start; v <= high + step * 1e-9; v += step) {
    result.push(Math.round(v / step) * step);
  }
  return result;
}

/**
 * Quality against cost or simulated time for one scenario. Key configurations have their own shape, color and
 * label; the adaptive and threshold sweeps are joined by lines; every other configuration is a separate grey
 * point. Vertical and horizontal bars are the evaluator's 95% intervals.
 */
@Component({
  selector: 'app-tradeoff-chart',
  imports: [DecimalPipe],
  templateUrl: './tradeoff-chart.html',
  styleUrl: './tradeoff-chart.css',
})
export class TradeoffChart {
  readonly points = input.required<ChartPoint[]>();
  readonly xLabel = input.required<string>();
  readonly yLabel = input.required<string>();
  /** Shown in the accessible description. */
  readonly caption = input.required<string>();
  readonly xDigits = input('1.2-2');

  protected readonly width = W;
  protected readonly height = H;
  protected readonly m = M;

  private readonly xDomain = computed(() => {
    const xs = this.points().flatMap((p) => [p.xLow, p.xHigh, p.x]);
    const max = Math.max(...xs, 0);
    return [0, max === 0 ? 1 : max * 1.08] as const;
  });

  private readonly yDomain = computed(() => {
    const ys = this.points().flatMap((p) => [p.yLow, p.yHigh]);
    const low = Math.min(...ys);
    const high = Math.max(...ys);
    const pad = Math.max((high - low) * 0.08, 0.002);
    return [low - pad, high + pad] as const;
  });

  protected readonly xTicks = computed(() =>
    ticks(...this.xDomain(), 6).filter((t) => t <= this.xDomain()[1]),
  );
  protected readonly yTicks = computed(() =>
    ticks(...this.yDomain(), 6).filter((t) => t >= this.yDomain()[0]),
  );

  protected x(v: number): number {
    const [lo, hi] = this.xDomain();
    return M.left + ((v - lo) / (hi - lo)) * (W - M.left - M.right);
  }

  protected y(v: number): number {
    const [lo, hi] = this.yDomain();
    return H - M.bottom - ((v - lo) / (hi - lo)) * (H - M.top - M.bottom);
  }

  /** The sweeps as polylines, in parameter order. */
  protected readonly lines = computed(() => {
    const bySweep = new Map<string, ChartPoint[]>();
    for (const p of this.points()) {
      if (p.sweep) {
        bySweep.set(p.sweep.id, [...(bySweep.get(p.sweep.id) ?? []), p]);
      }
    }
    return [...bySweep.entries()]
      .filter(([, ps]) => ps.length > 1)
      .map(([id, ps]) => ({
        id,
        cls: id.startsWith('adaptive') ? 'line adaptive' : 'line threshold',
        path: [...ps]
          .sort((a, b) => a.sweep!.order - b.sweep!.order)
          .map((p) => `${this.x(p.x).toFixed(1)},${this.y(p.y).toFixed(1)}`)
          .join(' '),
      }));
  });

  /** Other points first, so the key configurations are drawn on top. */
  protected readonly ordered = computed(() =>
    [...this.points()].sort((a, b) => (a.role ? 1 : 0) - (b.role ? 1 : 0)),
  );

  /**
   * Labels of the key configurations. Each takes the first position (right, left, above, below, then further
   * out) inside the plot that covers no point and no label placed before it; if every position covers some
   * point, the first one that covers no key point. Labels let the mouse pass through to the points below.
   */
  protected readonly labels = computed(() => {
    const keys = this.points().filter((p) => p.role);
    const markers = keys.map((p) => box(this.x(p.x) - 10, this.y(p.y) - 10, 20, 20));
    const dots = this.points()
      .filter((p) => !p.role)
      .map((p) => box(this.x(p.x) - 6, this.y(p.y) - 6, 12, 12));
    const placed: Box[] = [];
    const result: { text: string; role: KeyRole; lx: number; ly: number; anchor: string }[] = [];
    for (const p of keys) {
      const px = this.x(p.x);
      const py = this.y(p.y);
      const w = p.label.length * 7.6;
      const candidates = [
        { lx: px + 13, ly: py + 5, anchor: 'start', b: box(px + 13, py - 9, w, 18) },
        { lx: px - 13, ly: py + 5, anchor: 'end', b: box(px - 13 - w, py - 9, w, 18) },
        { lx: px, ly: py - 16, anchor: 'middle', b: box(px - w / 2, py - 30, w, 18) },
        { lx: px, ly: py + 27, anchor: 'middle', b: box(px - w / 2, py + 13, w, 18) },
        { lx: px + 13, ly: py + 25, anchor: 'start', b: box(px + 13, py + 11, w, 18) },
        { lx: px + 13, ly: py - 15, anchor: 'start', b: box(px + 13, py - 29, w, 18) },
        { lx: px - 13, ly: py + 25, anchor: 'end', b: box(px - 13 - w, py + 11, w, 18) },
        { lx: px - 13, ly: py - 15, anchor: 'end', b: box(px - 13 - w, py - 29, w, 18) },
      ];
      const inside = (b: Box) =>
        b.x >= M.left + 2 && b.x + b.w <= W - M.right && b.y >= M.top && b.y + b.h <= H - M.bottom;
      const free = (b: Box) =>
        inside(b) && !markers.some((m) => overlaps(b, m)) && !placed.some((q) => overlaps(b, q));
      const clear = (b: Box) => free(b) && !dots.some((d) => overlaps(b, d));
      const choice =
        candidates.find((c) => clear(c.b)) ??
        candidates.find((c) => free(c.b)) ??
        candidates.find((c) => inside(c.b)) ??
        candidates[0];
      placed.push(choice.b);
      result.push({
        text: p.label,
        role: p.role!,
        lx: choice.lx,
        ly: choice.ly,
        anchor: choice.anchor,
      });
    }
    return result;
  });

  /**
   * Names of other points whose marker this point's marker covers (identical or nearly identical results), for
   * its tooltip: a covered point cannot be hovered itself. Key points are drawn on top, with larger markers.
   */
  protected alsoHere(p: ChartPoint): string {
    const reach = p.role ? 10 : 6;
    const near = this.points().filter(
      (q) =>
        q !== p &&
        (p.role || !q.role) &&
        Math.abs(this.x(q.x) - this.x(p.x)) < reach &&
        Math.abs(this.y(q.y) - this.y(p.y)) < reach,
    );
    return near.length ? `; also here: ${near.map((q) => q.label).join(', ')}` : '';
  }

  /** Legend entries appear only for what the chart shows. */
  protected readonly hasAdaptiveSweep = computed(() =>
    this.points().some((p) => !p.role && p.sweep?.id.startsWith('adaptive')),
  );
  protected readonly hasThresholdSweep = computed(() =>
    this.points().some((p) => !p.role && p.sweep?.id === 'threshold'),
  );
  protected readonly hasOthers = computed(() => this.points().some((p) => !p.role && !p.sweep));

  /** Tick labels with as many decimals as the step needs. */
  protected readonly yDigits = computed(() => {
    const t = this.yTicks();
    const step = t.length > 1 ? t[1] - t[0] : 0.01;
    const exact = (d: number) => Math.abs(Math.round(step * 10 ** d) - step * 10 ** d) < 1e-6;
    const decimals = [2, 3].find(exact) ?? 4;
    return `1.${decimals}-${decimals}`;
  });

  protected pointClass(p: ChartPoint): string {
    if (p.role) {
      return `pt ${p.role}`;
    }
    if (p.sweep) {
      return p.sweep.id.startsWith('adaptive') ? 'pt sweep-adaptive' : 'pt sweep-threshold';
    }
    return 'pt other';
  }

  /** The marker shape: circle (adaptive), square (threshold), diamond (full), triangle (repayment first). */
  protected shape(p: ChartPoint): string {
    const cx = this.x(p.x);
    const cy = this.y(p.y);
    const r = p.role ? 7 : 4.5;
    switch (p.role) {
      case 'threshold':
        return `M${cx - r},${cy - r}h${2 * r}v${2 * r}h${-2 * r}z`;
      case 'full':
        return `M${cx},${cy - r - 2}l${r + 2},${r + 2}l${-(r + 2)},${r + 2}l${-(r + 2)},${-(r + 2)}z`;
      case 'repayment':
        return `M${cx},${cy - r - 1}l${r + 1},${2 * r}h${-2 * (r + 1)}z`;
      default:
        return `M${cx - r},${cy}a${r},${r} 0 1,0 ${2 * r},0a${r},${r} 0 1,0 ${-2 * r},0`;
    }
  }
}

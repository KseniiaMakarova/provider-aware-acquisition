"""Small, dependency-free SVG scatter charts for the study figures (quality against a resource).

Each point is a configuration; points of one family share a color and marker, the Pareto front is
drawn as a line, and every point keeps its label as a tooltip (``<title>``). Text and colors are
plain SVG, so the files open in any browser and can be included in the report.
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from xml.sax.saxutils import escape

WIDTH, HEIGHT = 760, 480
LEFT, RIGHT, TOP, BOTTOM = 72, 200, 40, 56
# Color-blind-safe qualitative palette (Okabe–Ito).
PALETTE = ("#0072B2", "#E69F00", "#009E73", "#CC79A7", "#56B4E9", "#D55E00", "#F0E442", "#000000", "#999999")


@dataclass(frozen=True)
class Point:
    x: float
    y: float
    label: str
    family: str


def _ticks(low: float, high: float, count: int = 5) -> list[float]:
    if high <= low:
        return [low]
    raw = (high - low) / count
    magnitude = 10 ** math.floor(math.log10(raw))
    step = min((m * magnitude for m in (1, 2, 2.5, 5, 10) if m * magnitude >= raw), default=raw)
    start = math.ceil(low / step) * step
    ticks = []
    value = start
    while value <= high + 1e-12:
        ticks.append(round(value, 10))
        value += step
    return ticks


def _fmt(value: float) -> str:
    return f"{value:g}" if abs(value) >= 1e-3 or value == 0 else f"{value:.1e}"


def scatter(points: list[Point], front: list[str], title: str, x_label: str, y_label: str) -> str:
    """An SVG document: points by family, the front (labels in ``front``) as a line through its points."""
    if not points:
        raise ValueError("no points")
    xs, ys = [p.x for p in points], [p.y for p in points]
    x_pad = (max(xs) - min(xs)) * 0.05 or abs(max(xs)) * 0.05 or 1.0
    y_pad = (max(ys) - min(ys)) * 0.08 or abs(max(ys)) * 0.02 or 0.01
    x0, x1 = min(xs) - x_pad, max(xs) + x_pad
    y0, y1 = min(ys) - y_pad, max(ys) + y_pad
    plot_w, plot_h = WIDTH - LEFT - RIGHT, HEIGHT - TOP - BOTTOM

    def px(x: float) -> float:
        return LEFT + (x - x0) / (x1 - x0) * plot_w

    def py(y: float) -> float:
        return TOP + plot_h - (y - y0) / (y1 - y0) * plot_h

    families = sorted({p.family for p in points})
    color = {f: PALETTE[i % len(PALETTE)] for i, f in enumerate(families)}
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{HEIGHT}" '
           f'viewBox="0 0 {WIDTH} {HEIGHT}" font-family="Arial, Helvetica, sans-serif" font-size="12">',
           f'<rect width="{WIDTH}" height="{HEIGHT}" fill="#ffffff"/>',
           f'<text x="{LEFT}" y="22" font-size="15" font-weight="bold">{escape(title)}</text>']
    for t in _ticks(x0, x1):
        out.append(f'<line x1="{px(t):.1f}" y1="{TOP}" x2="{px(t):.1f}" y2="{TOP + plot_h}" stroke="#e5e5e5"/>')
        out.append(f'<text x="{px(t):.1f}" y="{TOP + plot_h + 16}" text-anchor="middle">{_fmt(t)}</text>')
    for t in _ticks(y0, y1):
        out.append(f'<line x1="{LEFT}" y1="{py(t):.1f}" x2="{LEFT + plot_w}" y2="{py(t):.1f}" stroke="#e5e5e5"/>')
        out.append(f'<text x="{LEFT - 6}" y="{py(t) + 4:.1f}" text-anchor="end">{_fmt(t)}</text>')
    out.append(f'<rect x="{LEFT}" y="{TOP}" width="{plot_w}" height="{plot_h}" fill="none" stroke="#333333"/>')
    out.append(f'<text x="{LEFT + plot_w / 2:.1f}" y="{HEIGHT - 14}" text-anchor="middle">{escape(x_label)}</text>')
    out.append(f'<text transform="translate(18 {TOP + plot_h / 2:.1f}) rotate(-90)" text-anchor="middle">'
               f'{escape(y_label)}</text>')
    on_front = sorted((p for p in points if p.label in front), key=lambda p: p.x)
    if len(on_front) > 1:
        path = " ".join(f"{px(p.x):.1f},{py(p.y):.1f}" for p in on_front)
        out.append(f'<polyline points="{path}" fill="none" stroke="#333333" stroke-dasharray="4 3"/>')
    for p in points:
        c = color[p.family]
        ring = ' stroke="#000000" stroke-width="2"' if p.label in front else ' stroke="#ffffff"'
        out.append(f'<circle cx="{px(p.x):.1f}" cy="{py(p.y):.1f}" r="5" fill="{c}"{ring}>'
                   f'<title>{escape(p.label)}: {_fmt(p.x)}, {_fmt(p.y)}</title></circle>')
    legend_x = LEFT + plot_w + 16
    for i, f in enumerate(families):
        y = TOP + 8 + i * 18
        out.append(f'<circle cx="{legend_x}" cy="{y}" r="5" fill="{color[f]}"/>')
        out.append(f'<text x="{legend_x + 10}" y="{y + 4}">{escape(f)}</text>')
    y = TOP + 8 + len(families) * 18 + 10
    out.append(f'<line x1="{legend_x - 5}" y1="{y}" x2="{legend_x + 5}" y2="{y}" stroke="#333333" '
               f'stroke-dasharray="4 3"/>')
    out.append(f'<text x="{legend_x + 10}" y="{y + 4}">Pareto front</text>')
    out.append("</svg>")
    return "\n".join(out) + "\n"

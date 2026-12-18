import type { ReactNode } from 'react';

// Tiny SVG charts (no chart library). Colours come from CSS classes so dark mode works.

export function Donut({ a, b, labelA, labelB, centre }: { a: number; b: number; labelA: string; labelB: string; centre: ReactNode }) {
  const total = a + b || 1;
  const r = 52, c = 2 * Math.PI * r;
  const share = a / total;
  return (
    <figure className="donut">
      <svg viewBox="0 0 140 140" role="img" aria-label={`${labelA} ${(share * 100).toFixed(0)} percent, ${labelB} ${(100 - share * 100).toFixed(0)} percent`}>
        <circle cx="70" cy="70" r={r} className="donut-b" />
        <circle cx="70" cy="70" r={r} className="donut-a" strokeDasharray={`${c * share} ${c}`} transform="rotate(-90 70 70)" />
        <text x="70" y="74" textAnchor="middle" className="donut-centre">{centre}</text>
      </svg>
      <figcaption className="legend">
        <span><i className="dot in" /> {labelA}</span><span><i className="dot out" /> {labelB}</span>
      </figcaption>
    </figure>
  );
}

export interface StackItem { label: string; a: number; b: number }

/** One stacked bar per item: a (bottom, teal) and b (top, navy). */
export function StackedBars({ items, nameA, nameB, format }: {
  items: StackItem[]; nameA: string; nameB: string; format: (n: number) => string;
}) {
  if (items.length === 0) return null;
  const W = 560, H = 200, pad = 28;
  const max = Math.max(...items.map((i) => i.a + i.b), 1);
  const step = (W - pad * 2) / items.length;
  const barW = Math.min(36, step * 0.6);
  const h = (v: number) => (v / max) * (H - pad * 2);
  return (
    <figure className="chart">
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${nameA} and ${nameB} per period`}>
        <line x1={pad} y1={H - pad} x2={W - pad} y2={H - pad} className="axis" />
        {items.map((it, i) => {
          const x = pad + step * i + (step - barW) / 2;
          return (
            <g key={it.label}>
              <rect x={x} y={H - pad - h(it.a)} width={barW} height={h(it.a)} className="bar-in">
                <title>{`${it.label}: ${nameA} ${format(it.a)}`}</title></rect>
              <rect x={x} y={H - pad - h(it.a) - h(it.b)} width={barW} height={h(it.b)} className="bar-out">
                <title>{`${it.label}: ${nameB} ${format(it.b)}`}</title></rect>
              <text x={x + barW / 2} y={H - 10} textAnchor="middle" className="axis-label">{it.label}</text>
            </g>
          );
        })}
      </svg>
      <figcaption className="legend">
        <span><i className="dot in" /> {nameA}</span><span><i className="dot out" /> {nameB}</span>
      </figcaption>
    </figure>
  );
}

export interface RunPoint { id: number; label: string; found: number; ok: boolean; matched: number }

/** Reconciliation history: one bar per run, height = discrepancies found; red when the run FAILED. */
export function RunHistoryChart({ points }: { points: RunPoint[] }) {
  if (points.length === 0) return null;
  const W = 600, H = 150, pad = 24;
  const max = Math.max(...points.map((p) => p.found), 1);
  const step = (W - pad * 2) / points.length;
  const barW = Math.max(2, Math.min(18, step * 0.7));
  return (
    <figure className="chart">
      <svg viewBox={`0 0 ${W} ${H}`} role="img"
           aria-label={`Discrepancies found in the last ${points.length} reconciliation runs; ${points.filter((p) => !p.ok).length} failed`}>
        <line x1={pad} y1={H - pad} x2={W - pad} y2={H - pad} className="axis" />
        {points.map((p, i) => {
          const hgt = p.ok ? Math.max((p.found / max) * (H - pad * 2), p.found ? 3 : 1) : H - pad * 2;
          return (
            <rect key={p.id} x={pad + step * i + (step - barW) / 2} y={H - pad - hgt} width={barW} height={hgt}
                  className={p.ok ? (p.found ? 'bar-warn' : 'bar-in') : 'bar-bad'}>
              <title>{`Run ${p.id} · ${p.label} · ${p.ok ? `${p.found} discrepancies, ${p.matched} matched` : 'failed'}`}</title>
            </rect>
          );
        })}
      </svg>
      <figcaption className="legend">
        <span><i className="dot in" /> no discrepancies</span><span><i className="dot warn" /> discrepancies found (height)</span>
        <span><i className="dot bad" /> run failed</span>
      </figcaption>
    </figure>
  );
}

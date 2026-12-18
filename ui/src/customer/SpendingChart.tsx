import { money } from '../components/format';
import type { DayTotals } from './statement';

// Simple paired bars per day: money in (teal) and money out (navy). Plain SVG, no chart library.
export function SpendingChart({ days, currency }: { days: DayTotals[]; currency: string }) {
  if (days.length === 0) return <p className="muted">No entries to chart yet.</p>;
  const max = Math.max(...days.map((d) => Math.max(d.moneyIn, d.moneyOut)), 1);
  const W = 560, H = 190, pad = 28, barW = Math.min(26, (W - pad * 2) / days.length / 2.6);
  const step = (W - pad * 2) / days.length;
  const h = (v: number) => (v / max) * (H - pad * 2);
  const totalIn = days.reduce((s, d) => s + d.moneyIn, 0);
  const totalOut = days.reduce((s, d) => s + d.moneyOut, 0);
  return (
    <figure className="chart">
      <svg viewBox={`0 0 ${W} ${H}`} role="img"
           aria-label={`Money in ${money(totalIn, currency)} and money out ${money(totalOut, currency)} over ${days.length} days`}>
        <line x1={pad} y1={H - pad} x2={W - pad} y2={H - pad} className="axis" />
        {days.map((d, i) => {
          const x = pad + step * i + step / 2;
          return (
            <g key={d.day}>
              <rect x={x - barW - 1} y={H - pad - h(d.moneyIn)} width={barW} height={h(d.moneyIn)} className="bar-in" rx="3">
                <title>{`${d.day}: in ${money(d.moneyIn, currency)}`}</title></rect>
              <rect x={x + 1} y={H - pad - h(d.moneyOut)} width={barW} height={h(d.moneyOut)} className="bar-out" rx="3">
                <title>{`${d.day}: out ${money(d.moneyOut, currency)}`}</title></rect>
              <text x={x} y={H - 8} textAnchor="middle" className="axis-label">{d.day.slice(5)}</text>
            </g>
          );
        })}
      </svg>
      <figcaption className="legend">
        <span><i className="dot in" /> Money in {money(totalIn, currency)}</span>
        <span><i className="dot out" /> Money out {money(totalOut, currency)}</span>
      </figcaption>
    </figure>
  );
}

import { useState } from 'react';
import { config } from '../config';
import { usePageTitle } from '../components/Ui';
import { authHeaders } from '../auth/session';

// Reachability is checked THROUGH the gateway (the only thing the browser may call). Any HTTP answer = reachable;
// a 502/503/504 or no answer = not reachable.
const CHECKS = [
  { name: 'api-gateway', path: '/api/v1/reconciliation/runs?limit=1', note: 'answers at all' },
  { name: 'banking-service', path: '/api/v1/customers?size=1', note: 'via /api/v1/customers' },
  { name: 'reconciliation-service', path: '/api/v1/reconciliation/runs?limit=1', note: 'via /api/v1/reconciliation/runs' },
  { name: 'notification-service', path: '/api/v1/notifications?account=ACC-0', note: 'via /api/v1/notifications' },
] as const;

type Result = { ok: boolean; text: string };

async function check(path: string): Promise<Result> {
  const started = performance.now();
  try {
    const res = await fetch(`${config.apiBaseUrl}${path}`, { headers: { Accept: 'application/json', ...authHeaders() } });
    const ms = Math.round(performance.now() - started);
    return { ok: ![502, 503, 504].includes(res.status), text: `HTTP ${res.status} in ${ms} ms` };
  } catch {
    return { ok: false, text: 'no answer' };
  }
}

const LINKS = [
  { name: 'Grafana', url: config.grafanaUrl, text: 'Dashboards: overview, gateway, logs' },
  { name: 'Jaeger', url: config.jaegerUrl, text: 'Traces (search by correlationId)' },
  { name: 'Kafka UI', url: config.kafkaUiUrl, text: 'Topics, consumer groups, the DLT' },
  { name: 'Prometheus alerts', url: `${config.prometheusUrl}/alerts`, text: 'Alert rules and what is firing' },
  { name: 'Gateway health (JSON)', url: `${config.apiBaseUrl}/actuator/health`, text: 'api-gateway actuator health' },
];

export function SystemPage() {
  usePageTitle('System');
  const [results, setResults] = useState<Record<string, Result>>({});
  const [busy, setBusy] = useState(false);

  async function run() {
    setBusy(true);
    const out: Record<string, Result> = {};
    for (const c of CHECKS) out[c.name] = await check(c.path);
    setResults(out);
    setBusy(false);
  }

  return (
    <section aria-labelledby="h-sys">
      <h1 id="h-sys">System</h1>
      <h2>Tools</h2>
      <div className="cards">
        {LINKS.map((l) => (
          <article key={l.name} className="card">
            <h3><a href={l.url} target="_blank" rel="noreferrer">{l.name}</a></h3>
            <p className="muted">{l.text}</p>
          </article>
        ))}
      </div>

      <h2>Service checks (through the gateway)</h2>
      <button type="button" onClick={() => void run()} disabled={busy}>{busy ? 'Checking…' : 'Check now'}</button>
      <div className="table-wrap"><table>
        <caption className="sr-only">Service checks</caption>
        <thead><tr><th>Service</th><th>Check</th><th>Result</th></tr></thead>
        <tbody>{CHECKS.map((c) => (
          <tr key={c.name}><td>{c.name}</td><td className="muted">{c.note}</td>
            <td>{results[c.name]
              ? <><span className={results[c.name].ok ? 'badge ok' : 'badge bad'}>{results[c.name].ok ? 'reachable' : 'down'}</span> {results[c.name].text}</>
              : <span className="muted">not checked</span>}</td></tr>
        ))}</tbody>
      </table></div>
    </section>
  );
}

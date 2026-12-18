import { useEffect, useRef, useState } from 'react';
import { api, ApiError, type ResponseMeta } from '../api/client';
import { useApi } from '../api/useApi';
import { ResponseBar } from '../components/Meta';
import { Async, ErrorBox } from '../components/State';
import { Drawer, EmptyState, usePageTitle } from '../components/Ui';
import { when } from '../components/format';
import type { Discrepancy, ReconRun } from '../types';
import { filterDiscrepancies, subject } from './adminLogic';

const TYPES = ['MISSING_EVENT', 'PHANTOM_EVENT', 'MISMATCH', 'UNBALANCED_LEDGER', 'BALANCE_DRIFT'];

function RunNow({ onDone }: { onDone: () => void }) {
  const [busy, setBusy] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [errMeta, setErrMeta] = useState<ResponseMeta | null>(null);
  const [result, setResult] = useState<{ run: ReconRun; meta: ResponseMeta } | null>(null);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearInterval(timer.current), []);

  async function run() {
    setBusy(true); setError(null); setResult(null); setErrMeta(null); setElapsed(0);
    const started = Date.now();
    timer.current = window.setInterval(() => setElapsed(Math.round((Date.now() - started) / 1000)), 500);
    try {
      const r = await api.post<ReconRun>('/api/v1/reconciliation/run');
      setResult({ run: r.data, meta: r.meta });
      onDone();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Unexpected error');
      setErrMeta(e instanceof ApiError ? e.meta : null);
    } finally {
      window.clearInterval(timer.current);
      setBusy(false);
    }
  }

  return (
    <div className="card">
      <button type="button" onClick={() => void run()} disabled={busy}>{busy ? 'Running…' : 'Run now'}</button>
      <div aria-live="polite">
        {busy && <p className="spinner-line"><span className="spinner" aria-hidden="true" /> Reconciliation running… {elapsed} s</p>}
        {error && (<><ResponseBar meta={errMeta} /><ErrorBox message={error} onRetry={() => void run()} /></>)}
        {result && (
          <>
            <ResponseBar meta={result.meta} />
            <p className={result.run.status === 'COMPLETED' ? 'notice success' : 'notice error'}>
              Run {result.run.id} {result.run.status}: {result.run.transfersChecked ?? 0} transfers checked,{' '}
              {result.run.matched ?? 0} matched, {result.run.discrepanciesFound ?? 0} discrepancies.
              {result.run.error ? ` Error: ${result.run.error}` : ''}
            </p>
          </>
        )}
      </div>
    </div>
  );
}

function DiscrepancyDrawer({ d, runs, onClose }: { d: Discrepancy; runs: ReconRun[]; onClose: () => void }) {
  const firstRun = runs.find((r) => r.id === d.firstSeenRunId);
  return (
    <Drawer title={`Discrepancy ${d.id}`} onClose={onClose}>
      <dl className="detail">
        <dt>Type</dt><dd><code>{d.type}</code></dd>
        <dt>Status</dt><dd><span className={d.status === 'OPEN' ? 'badge bad' : 'badge ok'}>{d.status}</span></dd>
        <dt>Subject</dt><dd>{subject(d)}</dd>
        <dt>Expected</dt><dd>{d.expected ?? '–'}</dd>
        <dt>Actual</dt><dd>{d.actual ?? '–'}</dd>
        <dt>Details</dt><dd>{d.details ?? '–'}</dd>
        <dt>First seen</dt><dd>run {d.firstSeenRunId}{firstRun ? ` · ${when(firstRun.startedAt)}` : ''}</dd>
        <dt>Last seen</dt><dd>{when(d.lastSeenAt)}</dd>
        <dt>Resolved at</dt><dd>{d.resolvedAt ? when(d.resolvedAt) : 'not resolved'}</dd>
        <dt>Key</dt><dd><code>{d.discrepancyKey}</code></dd>
      </dl>
      {d.transferId != null && <p className="muted">Find transfer {d.transferId} on the <a href="#/admin/transfers">Transfers</a> page.</p>}
    </Drawer>
  );
}

export function ReconciliationPage() {
  usePageTitle('Reconciliation');
  const [status, setStatus] = useState<'' | 'OPEN' | 'RESOLVED'>('OPEN');
  const [type, setType] = useState('');
  const [selected, setSelected] = useState<Discrepancy | null>(null);
  const [runs, reloadRuns] = useApi<ReconRun[]>('/api/v1/reconciliation/runs?limit=20');
  const [disc, reloadDisc] = useApi<Discrepancy[]>(
    `/api/v1/reconciliation/discrepancies?limit=200${status ? `&status=${status}` : ''}`);

  return (
    <section aria-labelledby="h-rec">
      <h1 id="h-rec">Reconciliation</h1>
      <RunNow onDone={() => { reloadRuns(); reloadDisc(); }} />

      <h2>Runs</h2>
      <Async state={runs} reload={reloadRuns}>
        {(list) => list.length === 0 ? <EmptyState title="No runs yet">Press “Run now”.</EmptyState> : (
          <div className="table-wrap"><table>
            <caption className="sr-only">Latest reconciliation runs</caption>
            <thead><tr><th>Run</th><th>Started</th><th>Trigger</th><th>Status</th><th className="num">Transfers</th><th className="num">Events</th>
              <th className="num">Matched</th><th className="num">Discrepancies</th><th>Error</th></tr></thead>
            <tbody>{list.map((r) => (
              <tr key={r.id}><td>{r.id}</td><td>{when(r.startedAt)}</td><td>{r.trigger}</td>
                <td><span className={r.status === 'COMPLETED' ? 'badge ok' : 'badge bad'}>{r.status}</span></td>
                <td className="num">{r.transfersChecked ?? ''}</td><td className="num">{r.eventsChecked ?? ''}</td>
                <td className="num">{r.matched ?? ''}</td><td className="num">{r.discrepanciesFound ?? ''}</td><td>{r.error ?? ''}</td></tr>
            ))}</tbody>
          </table></div>
        )}
      </Async>

      <h2>Discrepancies</h2>
      <div className="inline-form">
        <label>Status
          <select value={status} onChange={(e) => setStatus(e.target.value as '' | 'OPEN' | 'RESOLVED')}>
            <option value="OPEN">OPEN</option><option value="RESOLVED">RESOLVED</option><option value="">All</option>
          </select></label>
        <label>Type
          <select value={type} onChange={(e) => setType(e.target.value)}>
            <option value="">All types</option>{TYPES.map((t) => <option key={t}>{t}</option>)}
          </select></label>
        <button type="button" className="secondary" onClick={reloadDisc}>Refresh</button>
      </div>
      <Async state={disc} reload={reloadDisc}>
        {(all) => {
          const list = filterDiscrepancies(all, status, type);
          return list.length === 0
            ? <EmptyState title={`No ${status ? status.toLowerCase() : ''} discrepancies`}>Nothing to show for this filter.</EmptyState>
            : (
              <div className="table-wrap"><table>
                <caption className="sr-only">Discrepancies</caption>
                <thead><tr><th>Type</th><th>Status</th><th>Subject</th><th>Expected</th><th>Actual</th><th>Last seen</th><th /></tr></thead>
                <tbody>{list.map((d) => (
                  <tr key={d.id}><td><code>{d.type}</code></td>
                    <td><span className={d.status === 'OPEN' ? 'badge bad' : 'badge ok'}>{d.status}</span></td>
                    <td>{subject(d)}</td><td>{d.expected ?? ''}</td><td>{d.actual ?? ''}</td><td>{when(d.lastSeenAt)}</td>
                    <td><button type="button" className="secondary" onClick={() => setSelected(d)}
                                aria-label={`Details of discrepancy ${d.id}`}>Details</button></td></tr>
                ))}</tbody>
              </table></div>
            );
        }}
      </Async>
      {selected && <DiscrepancyDrawer d={selected} runs={runs.status === 'ok' ? runs.data : []} onClose={() => setSelected(null)} />}
    </section>
  );
}

import { useApi } from '../api/useApi';
import { RunHistoryChart } from '../components/Charts';
import { Async } from '../components/State';
import { EmptyState, usePageTitle } from '../components/Ui';
import { when } from '../components/format';
import type { Discrepancy, Page, ReconRun, TransferResponse } from '../types';
import { coversToday, lastRun, openByType, runHistory, transfersTodayByStatus } from './adminLogic';

export function OverviewPage() {
  usePageTitle('Overview');
  const [runs, reloadRuns] = useApi<ReconRun[]>('/api/v1/reconciliation/runs?limit=30');
  const [open, reloadOpen] = useApi<Discrepancy[]>('/api/v1/reconciliation/discrepancies?status=OPEN&limit=500');
  const [transfers, reloadTransfers] = useApi<Page<TransferResponse>>('/api/v1/transfers?page=0&size=100');
  const reload = () => { reloadRuns(); reloadOpen(); reloadTransfers(); };

  return (
    <section aria-labelledby="h-over">
      <div className="page-head">
        <h1 id="h-over">Overview</h1>
        <button type="button" className="secondary" onClick={reload}>Refresh</button>
      </div>

      <div className="kpis">
        <section className="card kpi" aria-labelledby="k-run">
          <h2 id="k-run">Last reconciliation run</h2>
          <Async state={runs} reload={reloadRuns}>
            {(list) => {
              const r = lastRun(list);
              if (!r) return <EmptyState title="No runs yet">Run one on the Reconciliation page.</EmptyState>;
              return (
                <>
                  <p><span className={r.status === 'COMPLETED' ? 'badge ok' : 'badge bad'}>{r.status}</span> <span className="muted">{r.trigger}</span></p>
                  <p>{when(r.finishedAt ?? r.startedAt)}</p>
                  {r.error && <p className="err-text">{r.error}</p>}
                </>
              );
            }}
          </Async>
        </section>

        <section className="card kpi" aria-labelledby="k-match">
          <h2 id="k-match">Matched in last run</h2>
          <Async state={runs} reload={reloadRuns}>
            {(list) => {
              const r = lastRun(list);
              return r ? (
                <>
                  <p className="big">{r.matched ?? 0}</p>
                  <p className="muted">of {r.transfersChecked ?? 0} transfers checked, {r.eventsChecked ?? 0} events</p>
                </>
              ) : <EmptyState title="Nothing yet" />;
            }}
          </Async>
        </section>

        <section className="card kpi" aria-labelledby="k-open">
          <h2 id="k-open">Open discrepancies</h2>
          <Async state={open} reload={reloadOpen}>
            {(list) => {
              const byType = openByType(list);
              return (
                <>
                  <p className={`big ${list.length ? 'err-text' : 'in'}`}>{list.length}</p>
                  {byType.length === 0 ? <p className="muted">All clear.</p> : (
                    <ul className="plain">{byType.map(([type, n]) => <li key={type}><code>{type}</code> × {n}</li>)}</ul>
                  )}
                  <p><a href="#/admin/reconciliation">Open reconciliation</a></p>
                </>
              );
            }}
          </Async>
        </section>

        <section className="card kpi" aria-labelledby="k-today">
          <h2 id="k-today">Transfers today</h2>
          <Async state={transfers} reload={reloadTransfers}>
            {(p) => {
              const counts = transfersTodayByStatus(p.content);
              const total = Object.values(counts).reduce((a, b) => a + b, 0);
              return (
                <>
                  <p className="big">{total}{coversToday(p.content, p.totalElements) ? '' : '+'}</p>
                  <ul className="plain">{Object.entries(counts).map(([s, n]) => (
                    <li key={s}><span className={s === 'COMPLETED' ? 'badge ok' : 'badge bad'}>{s}</span> {n}</li>
                  ))}</ul>
                  {!coversToday(p.content, p.totalElements) && <p className="muted">Counted from the latest 100 transfers.</p>}
                </>
              );
            }}
          </Async>
        </section>
      </div>

      <section className="card" aria-labelledby="h-hist">
        <h2 id="h-hist">Reconciliation run history</h2>
        <Async state={runs} reload={reloadRuns}>
          {(list) => list.length === 0 ? <EmptyState title="No runs yet" /> : (
            <RunHistoryChart points={runHistory(list).map((r) => ({
              id: r.id, label: when(r.startedAt), found: r.discrepanciesFound ?? 0, ok: r.status === 'COMPLETED', matched: r.matched ?? 0,
            }))} />
          )}
        </Async>
      </section>
    </section>
  );
}

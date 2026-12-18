import { useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import { useApi } from '../api/useApi';
import { CorrelationLinks } from '../components/Meta';
import { Async, ErrorBox } from '../components/State';
import { EmptyState, Skeleton, usePageTitle } from '../components/Ui';
import { money, when } from '../components/format';
import type { Page, TransferResponse } from '../types';
import { filterTransfers } from './adminLogic';

const PAGE = 15;
const FEED_PAGES = 5;   // with a date filter: look at the newest 5 x 100 transfers

function Table({ rows }: { rows: TransferResponse[] }) {
  return (
    <div className="table-wrap"><table>
      <caption className="sr-only">Transfers, newest first</caption>
      <thead><tr><th>Id</th><th>When</th><th>From</th><th>To</th><th className="num">Amount</th><th>Status</th><th>Request (correlation id)</th></tr></thead>
      <tbody>{rows.map((t) => (
        <tr key={t.id}><td>{t.id}</td><td>{when(t.createdAt)}</td><td>{t.fromAccount}</td><td>{t.toAccount}</td>
          <td className="num">{money(t.amount)}</td>
          <td><span className={t.status === 'COMPLETED' ? 'badge ok' : 'badge bad'}>{t.status}</span>
            {t.failureReason && <div className="muted">{t.failureReason}</div>}</td>
          <td><CorrelationLinks id={t.correlationId} /></td></tr>
      ))}</tbody>
    </table></div>
  );
}

function Pager({ page, pages, total, onPage }: { page: number; pages: number; total: number; onPage: (p: number) => void }) {
  return (
    <p className="pager">
      <button type="button" className="secondary" disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</button>{' '}
      Page {page + 1} of {Math.max(pages, 1)} ({total} transfers){' '}
      <button type="button" className="secondary" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>Next</button>
    </p>
  );
}

/** No date filter: the server pages and filters (account, status). */
function ServerMode({ account, status }: { account: string; status: string }) {
  const [page, setPage] = useState(0);
  useEffect(() => setPage(0), [account, status]);
  const q = `page=${page}&size=${PAGE}${status ? `&status=${status}` : ''}${account ? `&account=${encodeURIComponent(account)}` : ''}`;
  const [state, reload] = useApi<Page<TransferResponse>>(`/api/v1/transfers?${q}`);
  return (
    <Async state={state} reload={reload}>
      {(p) => p.content.length === 0 ? <EmptyState title="No transfers match">Change the filters.</EmptyState> : (
        <><Table rows={p.content} /><Pager page={p.page} pages={p.totalPages} total={p.totalElements} onPage={setPage} /></>
      )}
    </Async>
  );
}

/**
 * With a date filter: the API has no date parameter, so load newest-first pages (server-filtered by account and status)
 * until the dates are covered, then filter and page in the browser.
 */
function DateMode({ account, status, from, to }: { account: string; status: string; from: string; to: string }) {
  const [state, setState] = useState<{ s: 'loading' } | { s: 'error' } | { s: 'ok'; rows: TransferResponse[]; truncated: boolean }>({ s: 'loading' });
  const [page, setPage] = useState(0);
  const [tick, setTick] = useState(0);
  useEffect(() => {
    let cancelled = false;
    setState({ s: 'loading' }); setPage(0);
    (async () => {
      const rows: TransferResponse[] = [];
      let truncated = false;
      const fromMs = from ? new Date(`${from}T00:00:00`).getTime() : null;
      for (let p = 0; p < FEED_PAGES; p++) {
        const q = `page=${p}&size=100${status ? `&status=${status}` : ''}${account ? `&account=${encodeURIComponent(account)}` : ''}`;
        const r = (await api.get<Page<TransferResponse>>(`/api/v1/transfers?${q}`)).data;
        rows.push(...r.content);
        if (p + 1 >= r.totalPages) break;
        if (fromMs !== null && r.content.length && new Date(r.content[r.content.length - 1].createdAt).getTime() < fromMs) break;
        if (p === FEED_PAGES - 1) truncated = true;
      }
      if (!cancelled) setState({ s: 'ok', rows, truncated });
    })().catch(() => { if (!cancelled) setState({ s: 'error' }); });
    return () => { cancelled = true; };
  }, [account, status, from, to, tick]);

  const filtered = useMemo(
    () => (state.s === 'ok' ? filterTransfers(state.rows, { account: '', status: '', from, to }) : []), [state, from, to]);

  if (state.s === 'loading') return <Skeleton rows={4} />;
  if (state.s === 'error') return <ErrorBox message="The transfers could not be loaded." onRetry={() => setTick((t) => t + 1)} />;
  const pages = Math.ceil(filtered.length / PAGE);
  return filtered.length === 0 ? <EmptyState title="No transfers in this period" /> : (
    <>
      {state.truncated && <p className="muted">Only the newest {FEED_PAGES * 100} transfers were searched.</p>}
      <Table rows={filtered.slice(page * PAGE, page * PAGE + PAGE)} />
      <Pager page={page} pages={pages} total={filtered.length} onPage={setPage} />
    </>
  );
}

export function TransfersPage() {
  usePageTitle('Transfers');
  const [account, setAccount] = useState('');
  const [status, setStatus] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');

  return (
    <section aria-labelledby="h-tr">
      <h1 id="h-tr">Transfers</h1>
      <div className="inline-form">
        <label>Account (sender or receiver)
          <input value={account} onChange={(e) => setAccount(e.target.value.trim())} pattern="[A-Za-z0-9\-]{1,20}" placeholder="any" /></label>
        <label>Status
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="">All</option><option>COMPLETED</option><option>REJECTED</option><option>FAILED</option>
          </select></label>
        <label>From <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label>To <input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
        <button type="button" className="secondary" onClick={() => { setAccount(''); setStatus(''); setFrom(''); setTo(''); }}>Clear filters</button>
      </div>
      {from || to ? <DateMode account={account} status={status} from={from} to={to} /> : <ServerMode account={account} status={status} />}
    </section>
  );
}

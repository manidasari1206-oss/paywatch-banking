import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import { useApi, useApiMany } from '../api/useApi';
import { Async } from '../components/State';
import { EmptyState, usePageTitle } from '../components/Ui';
import { when } from '../components/format';
import type { Account, Customer, Notification, Page } from '../types';
import { notificationCounts, type NotificationCounts } from './adminLogic';

const LIMIT = 200; // the most the notification API returns per call

async function countsFor(account: string): Promise<NotificationCounts> {
  const q = (s: string) => `/api/v1/notifications?account=${encodeURIComponent(account)}&status=${s}&limit=${LIMIT}`;
  const [sent, supp] = await Promise.all([api.get<Notification[]>(q('SENT')), api.get<Notification[]>(q('SUPPRESSED'))]);
  return notificationCounts(sent.data, supp.data, LIMIT);
}

function AllAccounts() {
  const [customers] = useApi<Page<Customer>>('/api/v1/customers?size=100');
  const ids = customers.status === 'ok' ? customers.data.content.map((c) => `/api/v1/customers/${c.id}/accounts`) : null;
  const [accounts] = useApiMany<Account[]>(ids);
  const [rows, setRows] = useState<Array<{ account: string; counts?: NotificationCounts; failed?: boolean }>>([]);
  const [busy, setBusy] = useState(false);

  async function loadAll() {
    if (accounts.status !== 'ok') return;
    const numbers = accounts.data.flat().map((a) => a.accountNumber);
    setBusy(true);
    setRows(numbers.map((account) => ({ account })));
    for (const account of numbers) { // one account at a time: stays well under the gateway's rate limit
      try {
        const counts = await countsFor(account);
        setRows((r) => r.map((x) => (x.account === account ? { account, counts } : x)));
      } catch {
        setRows((r) => r.map((x) => (x.account === account ? { account, failed: true } : x)));
      }
      await new Promise((resolve) => setTimeout(resolve, 120));
    }
    setBusy(false);
  }

  return (
    <section className="card" aria-labelledby="h-allacc">
      <h2 id="h-allacc">All accounts</h2>
      <button type="button" onClick={() => void loadAll()} disabled={busy || accounts.status !== 'ok'}>
        {busy ? 'Loading…' : 'Load counts for all accounts'}</button>
      {rows.length > 0 && (
        <div className="table-wrap"><table>
          <caption className="sr-only">Notification counts per account</caption>
          <thead><tr><th>Account</th><th className="num">SENT</th><th className="num">SUPPRESSED</th></tr></thead>
          <tbody>{rows.map((r) => (
            <tr key={r.account}><td>{r.account}</td>
              {r.counts ? (<><td className="num">{r.counts.sent}{r.counts.capped && r.counts.sent >= LIMIT ? '+' : ''}</td>
                <td className="num">{r.counts.suppressed}{r.counts.capped && r.counts.suppressed >= LIMIT ? '+' : ''}</td></>)
                : <td colSpan={2}>{r.failed ? 'could not be loaded' : 'waiting…'}</td>}</tr>
          ))}</tbody>
        </table></div>
      )}
    </section>
  );
}

export function NotificationsMonitorPage() {
  usePageTitle('Notifications');
  const [account, setAccount] = useState('');
  const [submitted, setSubmitted] = useState<string | null>(null);
  const [status, setStatus] = useState('');
  const q = (s: string) => submitted ? `/api/v1/notifications?account=${encodeURIComponent(submitted)}&status=${s}&limit=${LIMIT}` : null;
  const [sent, reloadSent] = useApi<Notification[]>(q('SENT'));
  const [supp, reloadSupp] = useApi<Notification[]>(q('SUPPRESSED'));
  const reload = () => { reloadSent(); reloadSupp(); };

  return (
    <section aria-labelledby="h-notif">
      <h1 id="h-notif">Notifications monitor</h1>
      <form className="inline-form" onSubmit={(e: FormEvent) => { e.preventDefault(); setSubmitted(account.trim()); }}>
        <label>Account
          <input value={account} onChange={(e) => setAccount(e.target.value)} required pattern="[A-Za-z0-9\-]{1,20}" placeholder="ACC-1001" /></label>
        <label>Show
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="">Both</option><option value="SENT">SENT</option><option value="SUPPRESSED">SUPPRESSED</option>
          </select></label>
        <button type="submit">Check account</button>
      </form>
      <Async state={sent} reload={reload} idle={<EmptyState title="Pick an account">Enter an account number to see its alert counts.</EmptyState>}>
        {(s) => (
          <Async state={supp} reload={reload}>
            {(x) => {
              const counts = notificationCounts(s, x, LIMIT);
              const rows = [...(status === 'SUPPRESSED' ? [] : s), ...(status === 'SENT' ? [] : x)]
                .sort((a, b) => b.createdAt.localeCompare(a.createdAt));
              return (
                <>
                  <div className="kpis">
                    <div className="card kpi"><h2>SENT</h2><p className="big in">{counts.sent}</p></div>
                    <div className="card kpi"><h2>SUPPRESSED</h2><p className="big err-text">{counts.suppressed}</p></div>
                  </div>
                  {counts.capped && <p className="muted">The API returns at most {LIMIT} per status, so these counts may be higher.</p>}
                  {rows.length === 0 ? <EmptyState title="No notifications for this account" /> : (
                    <div className="table-wrap"><table>
                      <caption className="sr-only">Notifications</caption>
                      <thead><tr><th>When</th><th>Status</th><th>Type</th><th>Message</th></tr></thead>
                      <tbody>{rows.slice(0, 50).map((n) => (
                        <tr key={n.id}><td>{when(n.createdAt)}</td>
                          <td><span className={n.status === 'SENT' ? 'badge ok' : 'badge warn'}>{n.status}</span></td>
                          <td>{n.type}</td><td>{n.message}</td></tr>
                      ))}</tbody>
                    </table></div>
                  )}
                </>
              );
            }}
          </Async>
        )}
      </Async>
      <AllAccounts />
    </section>
  );
}

import { useState } from 'react';
import { api } from '../api/client';
import { useApi, useApiMany } from '../api/useApi';
import { Friendly } from '../components/State';
import { maskAccount, money, when } from '../components/format';
import { useAuth } from '../auth/AuthContext';
import type { Account, Customer, Page, StatementLine } from '../types';
import { friendlyDescription } from './statement';
import { openOwnAccount, OPEN_ACCOUNT_DONE, OPEN_ACCOUNT_FAILED, OPEN_ACCOUNT_HINT } from './openAccount';

const TILES = [
  { page: 'send', label: 'Send money', hint: 'Pay another account', icon: '↗' },
  { page: 'statements', label: 'Statements', hint: 'Transactions and insights', icon: '▤' },
  { page: 'loans', label: 'Loans', hint: 'EMI calculator', icon: '◔' },
  { page: 'deposits', label: 'Deposits', hint: 'Fixed deposit calculator', icon: '◆' },
  { page: 'offers', label: 'Offers', hint: 'Deals for you', icon: '★' },
] as const;

function totalsByCurrency(accounts: Account[]): Array<[string, number]> {
  const totals = new Map<string, number>();
  for (const a of accounts) totals.set(a.currency, (totals.get(a.currency) ?? 0) + a.balance);
  return [...totals.entries()];
}

function RecentActivity({ accounts }: { accounts: Account[] }) {
  const [state, reload] = useApiMany<Page<StatementLine>>(
    accounts.map((a) => `/api/v1/accounts/${encodeURIComponent(a.accountNumber)}/statement?page=0&size=5`));
  return (
    <section className="card" aria-labelledby="h-recent">
      <h2 id="h-recent">Recent activity</h2>
      <Friendly state={state} reload={reload}>
        {(pages) => {
          const items = pages
            .flatMap((p, i) => p.content.map((l) => ({ ...l, currency: accounts[i].currency, account: accounts[i].accountNumber })))
            .sort((a, b) => b.createdAt.localeCompare(a.createdAt)).slice(0, 6);
          if (items.length === 0) return <p>No activity yet.</p>;
          return (
            <ul className="activity">
              {items.map((l) => (
                <li key={l.lineId}>
                  <span className={`dir ${l.direction === 'CREDIT' ? 'in' : 'out'}`} aria-hidden="true">
                    {l.direction === 'CREDIT' ? '↓' : '↑'}</span>
                  <span className="grow">
                    <strong>{friendlyDescription(l.description)}</strong>
                    <span className="muted"> · {maskAccount(l.account)} · {when(l.createdAt)}</span>
                  </span>
                  <span className={l.direction === 'CREDIT' ? 'in' : 'out'}>
                    {l.direction === 'CREDIT' ? '+' : '−'}{money(l.amount, l.currency)}
                  </span>
                </li>
              ))}
            </ul>
          );
        }}
      </Friendly>
    </section>
  );
}

export function DashboardPage() {
  const { session } = useAuth();
  const id = session!.customerId!;
  const [customer] = useApi<Customer>(`/api/v1/customers/${id}`);
  const [accounts, reload] = useApi<Account[]>(`/api/v1/customers/${id}/accounts`);
  const name = customer.status === 'ok' ? customer.data.fullName : session!.displayName;

  return (
    <section aria-labelledby="h-dash">
      <h1 id="h-dash">Hello, {name.split(' ')[0]}</h1>
      <Friendly state={accounts} reload={reload}>
        {(list) => (
          <>
            <section className="card total" aria-labelledby="h-total">
              <h2 id="h-total">Total balance</h2>
              {list.length === 0 ? <p>You do not have an account yet.</p>
                : totalsByCurrency(list).map(([cur, sum]) => <p key={cur} className="big">{money(sum, cur)}</p>)}
            </section>

            <nav className="tiles" aria-label="Quick actions">
              {TILES.map((t) => (
                <a key={t.page} className="tile" href={`#/customer/${t.page}`}>
                  <span className="tile-icon" aria-hidden="true">{t.icon}</span>
                  <strong>{t.label}</strong><span className="muted">{t.hint}</span>
                </a>
              ))}
            </nav>

            <h2>Your accounts</h2>
            <div className="cards">
              {list.map((a) => (
                <article key={a.accountNumber} className="card account-card">
                  <p className="muted">{a.status === 'ACTIVE' ? 'Account' : `Account (${a.status.toLowerCase()})`}</p>
                  <p className="acct-no">{maskAccount(a.accountNumber)}</p>
                  <p className="big">{money(a.balance, a.currency)}</p>
                </article>
              ))}
            </div>

            <OpenAnotherAccount customerId={id} currency={list[0]?.currency ?? 'USD'} onOpened={reload} />

            {list.length > 0 && <RecentActivity accounts={list} />}
          </>
        )}
      </Friendly>
    </section>
  );
}

/** "Open another account": the customer opens one for themselves, always with a zero balance. */
function OpenAnotherAccount({ customerId, currency, onOpened }: { customerId: number; currency: string; onOpened: () => void }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);

  async function open() {
    setBusy(true);
    setMessage(null);
    try {
      await openOwnAccount(api.post, customerId, currency);
      setMessage({ ok: true, text: OPEN_ACCOUNT_DONE });
      onOpened();
    } catch {
      setMessage({ ok: false, text: OPEN_ACCOUNT_FAILED });
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="account-actions no-print">
      <button type="button" className="secondary" onClick={open} disabled={busy}>{busy ? 'Opening…' : 'Open another account'}</button>
      <p className={message ? (message.ok ? 'ok-text' : 'err-text') : 'muted'} role={message ? 'status' : undefined}>
        {message ? message.text : OPEN_ACCOUNT_HINT}
      </p>
    </div>
  );
}

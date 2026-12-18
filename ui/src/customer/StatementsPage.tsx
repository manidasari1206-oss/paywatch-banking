import { useMemo, useState } from 'react';
import { useApi } from '../api/useApi';
import { Friendly } from '../components/State';
import { maskAccount, money, when } from '../components/format';
import { useAuth } from '../auth/AuthContext';
import type { Account, Page, StatementLine } from '../types';
import { SpendingChart } from './SpendingChart';
import { applyFilters, friendlyDescription, totalsByDay, withRunningBalance, type Filters } from './statement';

function AccountStatement({ account }: { account: Account }) {
  // The latest 100 entries (page 0 starts at the newest line, which the running balance needs)
  const [state, reload] = useApi<Page<StatementLine>>(
    `/api/v1/accounts/${encodeURIComponent(account.accountNumber)}/statement?page=0&size=100`);
  const [filters, setFilters] = useState<Filters>({ search: '', direction: '', from: '', to: '' });
  const set = (patch: Partial<Filters>) => setFilters((f) => ({ ...f, ...patch }));

  const all = useMemo(
    () => (state.status === 'ok' ? withRunningBalance(state.data.content, account.balance) : []),
    [state, account.balance]);
  const rows = useMemo(() => applyFilters(all, filters), [all, filters]);
  const total = state.status === 'ok' ? state.data.totalElements : 0;

  return (
    <div>
      <section className="card" aria-labelledby="h-insights">
        <h2 id="h-insights">Spending insights</h2>
        <SpendingChart days={totalsByDay(rows)} currency={account.currency} />
      </section>

      <section className="card" aria-labelledby="h-lines">
        <h2 id="h-lines">Transactions</h2>
        <div className="inline-form">
          <label>Search
            <input type="search" value={filters.search} onChange={(e) => set({ search: e.target.value })}
                   placeholder="Description or amount" />
          </label>
          <label>Type
            <select value={filters.direction} onChange={(e) => set({ direction: e.target.value as Filters['direction'] })}>
              <option value="">All</option><option value="CREDIT">Money in</option><option value="DEBIT">Money out</option>
            </select>
          </label>
          <label>From <input type="date" value={filters.from} onChange={(e) => set({ from: e.target.value })} /></label>
          <label>To <input type="date" value={filters.to} onChange={(e) => set({ to: e.target.value })} /></label>
        </div>
        <Friendly state={state} reload={reload}>
          {() => rows.length === 0 ? <p>No transactions match.</p> : (
            <>
              <div className="table-wrap"><table>
                <thead><tr><th>Date</th><th>Description</th><th className="num">Amount</th><th className="num">Balance</th></tr></thead>
                <tbody>{rows.map((r) => (
                  <tr key={r.lineId}>
                    <td>{when(r.createdAt)}</td>
                    <td>{friendlyDescription(r.description)}</td>
                    <td className={`num ${r.direction === 'CREDIT' ? 'in' : 'out'}`}>
                      {r.direction === 'CREDIT' ? '+' : '−'}{money(r.amount, account.currency)}
                    </td>
                    <td className="num">{money(r.balanceAfter, account.currency)}</td>
                  </tr>
                ))}</tbody>
              </table></div>
              {total > 100 && <p className="muted">Showing your latest 100 of {total} entries.</p>}
            </>
          )}
        </Friendly>
      </section>
    </div>
  );
}

export function StatementsPage() {
  const { session } = useAuth();
  const [accounts, reload] = useApi<Account[]>(`/api/v1/customers/${session!.customerId}/accounts`);
  const [selected, setSelected] = useState('');

  return (
    <section aria-labelledby="h-statements">
      <h1 id="h-statements">Statements</h1>
      <Friendly state={accounts} reload={reload}>
        {(list) => {
          if (list.length === 0) return <p>You do not have an account yet.</p>;
          const account = list.find((a) => a.accountNumber === selected) ?? list[0];
          return (
            <>
              <label className="picker">Account
                <select value={account.accountNumber} onChange={(e) => setSelected(e.target.value)}>
                  {list.map((a) => (
                    <option key={a.accountNumber} value={a.accountNumber}>{maskAccount(a.accountNumber)} · {a.currency}</option>
                  ))}
                </select>
              </label>
              <p className="balance-line">Current balance <strong>{money(account.balance, account.currency)}</strong></p>
              <AccountStatement key={account.accountNumber} account={account} />
            </>
          );
        }}
      </Friendly>
    </section>
  );
}

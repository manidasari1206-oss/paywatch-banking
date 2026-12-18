import { useMemo, useState } from 'react';
import { useApi, useApiMany } from '../api/useApi';
import { Async } from '../components/State';
import { EmptyState, Skeleton, usePageTitle } from '../components/Ui';
import { money, when } from '../components/format';
import type { Account, Customer, Discrepancy, Page } from '../types';
import { ledgerCheck } from './adminLogic';

export function AccountsAdminPage() {
  usePageTitle('Accounts and customers');
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState('');
  const [customers, reloadCustomers] = useApi<Page<Customer>>(`/api/v1/customers?page=${page}&size=10`);
  const paths = customers.status === 'ok' ? customers.data.content.map((c) => `/api/v1/customers/${c.id}/accounts`) : null;
  const [accounts, reloadAccounts] = useApiMany<Account[]>(paths);
  const [open] = useApi<Discrepancy[]>('/api/v1/reconciliation/discrepancies?status=OPEN&limit=500');
  const drift = open.status === 'ok' ? open.data : null;

  const rows = useMemo(() => {
    if (customers.status !== 'ok' || accounts.status !== 'ok') return [];
    const q = search.trim().toLowerCase();
    const all: Array<{ c: Customer; a: Account | null }> = [];
    customers.data.content.forEach((c, i) => {
      const own = accounts.data[i] ?? [];
      if (own.length === 0) all.push({ c, a: null });
      for (const a of own) all.push({ c, a });
    });
    return all.filter(({ c, a }) => !q || c.fullName.toLowerCase().includes(q) || c.email.toLowerCase().includes(q)
        || (a?.accountNumber.toLowerCase().includes(q) ?? false));
  }, [customers, accounts, search]);

  return (
    <section aria-labelledby="h-acc">
      <h1 id="h-acc">Accounts and customers</h1>
      <div className="inline-form">
        <label>Search this page
          <input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="name, email or account" /></label>
        <button type="button" className="secondary" onClick={() => { reloadCustomers(); reloadAccounts(); }}>Refresh</button>
      </div>
      <p className="muted">“Ledger check” is OK unless reconciliation has an open BALANCE_DRIFT for the account
        (balance column ≠ sum of its ledger lines). The ledger summary itself is internal and not exposed by the gateway.</p>
      <Async state={customers} reload={reloadCustomers}>
        {(p) => accounts.status === 'loading' || accounts.status === 'idle' ? <Skeleton rows={5} /> :
          accounts.status === 'error' ? <EmptyState title="Accounts could not be loaded"><button type="button" onClick={reloadAccounts}>Try again</button></EmptyState> : (
            rows.length === 0 ? <EmptyState title="No matching customers" /> : (
              <>
                <div className="table-wrap"><table>
                  <caption className="sr-only">Customers and their accounts</caption>
                  <thead><tr><th>Customer</th><th>Email</th><th>Account</th><th>Status</th><th className="num">Balance</th><th>Ledger check</th></tr></thead>
                  <tbody>{rows.map(({ c, a }) => (
                    <tr key={`${c.id}-${a?.accountNumber ?? 'none'}`}>
                      <td>{c.fullName}<div className="muted">#{c.id} · since {when(c.createdAt)}</div></td><td>{c.email}</td>
                      {a ? (
                        <>
                          <td>{a.accountNumber}</td><td>{a.status}</td><td className="num">{money(a.balance, a.currency)}</td>
                          <td>{drift === null ? '…' : ledgerCheck(a, drift) === 'OK'
                            ? <span className="badge ok">OK</span> : <span className="badge bad">DRIFT</span>}</td>
                        </>
                      ) : <td colSpan={4} className="muted">no account</td>}
                    </tr>
                  ))}</tbody>
                </table></div>
                <p className="pager">
                  <button type="button" className="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>{' '}
                  Page {p.page + 1} of {Math.max(p.totalPages, 1)} ({p.totalElements} customers){' '}
                  <button type="button" className="secondary" disabled={page + 1 >= p.totalPages} onClick={() => setPage(page + 1)}>Next</button>
                </p>
              </>
            ))}
      </Async>
    </section>
  );
}

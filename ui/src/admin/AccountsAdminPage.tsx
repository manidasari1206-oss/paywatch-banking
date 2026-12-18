import { useMemo, useState, type FormEvent } from 'react';
import { api } from '../api/client';
import { useApi, useApiMany } from '../api/useApi';
import { Async } from '../components/State';
import { Drawer, EmptyState, Skeleton, usePageTitle } from '../components/Ui';
import { money, when } from '../components/format';
import type { Account, Customer, Discrepancy, Page } from '../types';
import { accountsPath, createCustomer, customerBody, CUSTOMERS_PATH, formError, openAccount, openAccountBody } from './accountAdmin';
import { ledgerCheck } from './adminLogic';

const PAGE_SIZE = 10;

function AddCustomerForm({ onCreated }: { onCreated: (c: Customer) => void }) {
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setDone(null);
    const built = customerBody(name, email, password);
    if (!built.ok) { setError(built.error); return; }
    setBusy(true);
    setError(null);
    try {
      const created = await createCustomer(api.post, built.body);
      setDone(`Customer ${created.fullName} (#${created.id}) created. They can sign in with their email and the initial password.`);
      setName(''); setEmail(''); setPassword('');
      onCreated(created);
    } catch (err) {
      setError(formError(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="card" onSubmit={submit} aria-labelledby="h-add-customer">
      <h2 id="h-add-customer">Add customer</h2>
      <div className="form-row">
        <label>Name<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={120} autoComplete="off" /></label>
        <label>Email (their username)<input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required maxLength={254} autoComplete="off" /></label>
        <label>Initial password<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required minLength={8} maxLength={72} autoComplete="new-password" /></label>
        <button type="submit" disabled={busy}>{busy ? 'Creating…' : 'Create customer'}</button>
      </div>
      {error && <p role="alert" className="err-text">{error}</p>}
      {done && <p role="status" className="ok-text">{done}</p>}
    </form>
  );
}

function OpenAccountDrawer({ customer, defaultCurrency, onClose, onOpened }: {
  customer: Customer; defaultCurrency: string; onClose: () => void; onOpened: () => void;
}) {
  const [currency, setCurrency] = useState(defaultCurrency);
  const [deposit, setDeposit] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<Account | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    const built = openAccountBody(currency, deposit);
    if (!built.ok) { setError(built.error); return; }
    setBusy(true);
    setError(null);
    try {
      setDone(await openAccount(api.post, customer.id, built.body));
      onOpened();
    } catch (err) {
      setError(formError(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Drawer title={`Open account for ${customer.fullName}`} onClose={onClose}>
      <form onSubmit={submit} className="form">
        <label>Currency<input value={currency} onChange={(e) => setCurrency(e.target.value.toUpperCase())} required maxLength={3} pattern="[A-Za-z]{3}" /></label>
        <label>Initial deposit (optional)
          <input value={deposit} onChange={(e) => setDeposit(e.target.value)} inputMode="decimal" placeholder="0.00" autoComplete="off" />
        </label>
        <p className="muted">Empty = the account opens with a zero balance. A deposit is posted as a normal cash deposit (balanced journal entry).</p>
        {error && <p role="alert" className="err-text">{error}</p>}
        {done && <p role="status" className="ok-text">Account {done.accountNumber} opened with a balance of {money(done.balance, done.currency)}.</p>}
        <div className="actions">
          <button type="submit" disabled={busy}>{busy ? 'Opening…' : 'Open account'}</button>
          <button type="button" className="secondary" onClick={onClose}>{done ? 'Done' : 'Cancel'}</button>
        </div>
      </form>
    </Drawer>
  );
}

export function AccountsAdminPage() {
  usePageTitle('Accounts and customers');
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState('');
  const [opening, setOpening] = useState<Customer | null>(null);
  const [customers, reloadCustomers] = useApi<Page<Customer>>(`${CUSTOMERS_PATH}?page=${page}&size=${PAGE_SIZE}`);
  const paths = customers.status === 'ok' ? customers.data.content.map((c) => accountsPath(c.id)) : null;
  const [accounts, reloadAccounts] = useApiMany<Account[]>(paths);
  const [open] = useApi<Discrepancy[]>('/api/v1/reconciliation/discrepancies?status=OPEN&limit=500');
  const drift = open.status === 'ok' ? open.data : null;

  const rows = useMemo(() => {
    if (customers.status !== 'ok' || accounts.status !== 'ok') return [];
    const q = search.trim().toLowerCase();
    const all: Array<{ c: Customer; a: Account | null; first: boolean }> = [];
    customers.data.content.forEach((c, i) => {
      const own = accounts.data[i] ?? [];
      if (own.length === 0) all.push({ c, a: null, first: true });
      own.forEach((a, n) => all.push({ c, a, first: n === 0 }));   // a customer can own many accounts: one row each
    });
    return all.filter(({ c, a }) => !q || c.fullName.toLowerCase().includes(q) || c.email.toLowerCase().includes(q)
        || (a?.accountNumber.toLowerCase().includes(q) ?? false));
  }, [customers, accounts, search]);

  function refresh() { reloadCustomers(); reloadAccounts(); }

  // The list is ordered by id, so a new customer is on the last page: go there.
  function created() {
    if (customers.status === 'ok') setPage(Math.floor(customers.data.totalElements / PAGE_SIZE));
    refresh();
  }

  return (
    <section aria-labelledby="h-acc">
      <h1 id="h-acc">Accounts and customers</h1>
      <div className="admin-forms"><AddCustomerForm onCreated={created} /></div>
      <div className="inline-form">
        <label>Search this page
          <input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="name, email or account" /></label>
        <button type="button" className="secondary" onClick={refresh}>Refresh</button>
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
                  <tbody>{rows.map(({ c, a, first }) => (
                    <tr key={`${c.id}-${a?.accountNumber ?? 'none'}`}>
                      <td>{c.fullName}<div className="muted">#{c.id} · since {when(c.createdAt)}</div>
                        {first && <button type="button" className="secondary" onClick={() => setOpening(c)}>Open account</button>}</td>
                      <td>{c.email}</td>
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
      {opening && (
        <OpenAccountDrawer customer={opening} onClose={() => setOpening(null)} onOpened={refresh}
          defaultCurrency={accounts.status === 'ok' && customers.status === 'ok'
            ? accounts.data[customers.data.content.findIndex((c) => c.id === opening.id)]?.[0]?.currency ?? 'USD' : 'USD'} />
      )}
    </section>
  );
}

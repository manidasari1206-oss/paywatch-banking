import { useState, type FormEvent } from 'react';
import { useApi } from './api/useApi';
import { ErrorBox, Loading } from './components/State';
import { Logo } from './components/Logo';
import { useAuth } from './auth/AuthContext';
import { HOME } from './auth/routes';
import type { Customer, Page } from './types';

const ADMIN = 'admin';

export function SignInPage() {
  const { signIn } = useAuth();
  const [customers, reload] = useApi<Page<Customer>>('/api/v1/customers?size=100');
  const [choice, setChoice] = useState('');

  function submit(e: FormEvent) {
    e.preventDefault();
    if (choice === ADMIN) {
      signIn({ role: 'admin', displayName: 'Admin' });
      window.location.hash = `#${HOME.admin}`;
    } else if (customers.status === 'ok') {
      const c = customers.data.content.find((x) => String(x.id) === choice);
      if (!c) return;
      signIn({ role: 'customer', customerId: c.id, displayName: c.fullName });
      window.location.hash = `#${HOME.customer}`;
    }
  }

  return (
    <main id="main" className="signin">
      <form className="card signin-card" onSubmit={submit}>
        <Logo size={56} />
        <h1>PayWatch</h1>
        <p className="demo-banner" role="note"><strong>Demo sign-in – no real security.</strong> Pick who you want to be.</p>
        {customers.status === 'loading' && <Loading what="Loading customers" />}
        {customers.status === 'error' && <ErrorBox message="The customer list could not be loaded." onRetry={reload} />}
        <label>Sign in as
          <select value={choice} onChange={(e) => setChoice(e.target.value)} required>
            <option value="" disabled>Choose…</option>
            <option value={ADMIN}>Admin</option>
            {customers.status === 'ok' && (
              <optgroup label="Customers">
                {customers.data.content.map((c) => <option key={c.id} value={c.id}>{c.fullName}</option>)}
              </optgroup>
            )}
          </select>
        </label>
        <button type="submit" disabled={!choice}>Sign in</button>
      </form>
    </main>
  );
}

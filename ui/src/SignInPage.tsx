import { useEffect, useState, type FormEvent } from 'react';
import { Logo } from './components/Logo';
import { useAuth } from './auth/AuthContext';
import { login } from './auth/login';
import { HOME } from './auth/routes';
import { clearNotice, peekNotice } from './auth/session';

export const DEMO_NOTE = 'Demo sign-in. Admin: username admin. Customers: their email. Demo passwords are in infra/.env';

export interface SignInFormProps {
  username: string; password: string; busy: boolean;
  error: string | null;     // wrong username or password, too many attempts, ...
  notice: string | null;    // "Your session has expired. Please sign in again."
  onUsername: (v: string) => void; onPassword: (v: string) => void; onSubmit: (e: FormEvent) => void;
}

/** The form itself: plain props in, markup out. */
export function SignInForm(p: SignInFormProps) {
  return (
    <form className="card signin-card" onSubmit={p.onSubmit}>
      <Logo size={56} />
      <h1>PayWatch</h1>
      <p className="demo-banner" role="note">{DEMO_NOTE}</p>
      {p.notice && <p role="status" className="notice info">{p.notice}</p>}
      <label>Username
        <input value={p.username} onChange={(e) => p.onUsername(e.target.value)} required autoComplete="username"
               autoCapitalize="none" spellCheck={false} />
      </label>
      <label>Password
        <input type="password" value={p.password} onChange={(e) => p.onPassword(e.target.value)} required
               autoComplete="current-password" />
      </label>
      {p.error && <p role="alert" className="err-text">{p.error}</p>}
      <button type="submit" disabled={p.busy || !p.username.trim() || !p.password}>{p.busy ? 'Signing in…' : 'Sign in'}</button>
    </form>
  );
}

export function SignInPage() {
  const { signIn } = useAuth();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice] = useState(() => peekNotice());
  useEffect(() => () => clearNotice(), []);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    const result = await login(username, password);
    if (!result.ok) {
      setError(result.message);
      setPassword('');
      setBusy(false);
      return;
    }
    signIn(result.session);
    window.location.hash = `#${HOME[result.session.role]}`;
  }

  return (
    <main id="main" className="signin">
      <SignInForm username={username} password={password} busy={busy} error={error} notice={notice}
                  onUsername={setUsername} onPassword={setPassword} onSubmit={submit} />
    </main>
  );
}

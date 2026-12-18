import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { clearNotice, clearSession, endSession, loadSession, saveSession, SESSION_ENDED_EVENT, type Session } from './session';

interface Auth {
  session: Session | null;
  signIn: (s: Session) => void;
  signOut: () => void;
}

const AuthContext = createContext<Auth | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(() => loadSession());
  const signIn = useCallback((s: Session) => { clearNotice(); saveSession(s); setSession(s); }, []);
  const signOut = useCallback(() => { clearNotice(); clearSession(); setSession(null); }, []);

  // An API call got 401 (token rejected): the session was cleared in session.ts, now the screen follows.
  useEffect(() => {
    const onEnded = () => setSession(null);
    window.addEventListener(SESSION_ENDED_EVENT, onEnded);
    return () => window.removeEventListener(SESSION_ENDED_EVENT, onEnded);
  }, []);

  // The token has a fixed lifetime: when it runs out, end the session without waiting for the next call.
  useEffect(() => {
    if (!session) return;
    const timer = window.setTimeout(() => endSession(), Math.max(session.expiresAt - Date.now(), 0));
    return () => window.clearTimeout(timer);
  }, [session]);

  const value = useMemo(() => ({ session, signIn, signOut }), [session, signIn, signOut]);
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): Auth {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}

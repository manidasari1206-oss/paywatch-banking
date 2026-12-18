// Demo sign-in: NO real security. The session only says who the demo user pretends to be.
// It is kept in sessionStorage (gone when the tab closes) and everything else reads it through this file,
// so a real login (JWT) can replace signInDemo() and authHeaders() later without touching the pages.

export type Role = 'customer' | 'admin';

export interface Session {
  role: Role;
  customerId?: number;   // set for customers
  displayName: string;
}

const KEY = 'paywatch.session';

export function loadSession(storage: Pick<Storage, 'getItem'> = sessionStorage): Session | null {
  try {
    const s = JSON.parse(storage.getItem(KEY) ?? 'null');
    if (s && (s.role === 'admin' || (s.role === 'customer' && Number.isInteger(s.customerId))) && typeof s.displayName === 'string') {
      return s as Session;
    }
  } catch { /* corrupt value: treat as signed out */ }
  return null;
}

export function saveSession(s: Session, storage: Pick<Storage, 'setItem'> = sessionStorage) {
  storage.setItem(KEY, JSON.stringify(s));
}

export function clearSession(storage: Pick<Storage, 'removeItem'> = sessionStorage) {
  storage.removeItem(KEY);
}

// With a real login this would return { Authorization: `Bearer ${token}` }.
export function authHeaders(): Record<string, string> {
  return {};
}

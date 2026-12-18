// The signed-in user, kept in sessionStorage (gone when the tab closes). Everything else reads it through this file.
// Since Step 9B the session holds the JWT that banking-service issued at login, and the time it stops being valid.

export type Role = 'customer' | 'admin';

export interface Session {
  role: Role;
  customerId?: number;   // set for customers
  displayName: string;
  token: string;         // the JWT, sent as "Authorization: Bearer <token>"
  expiresAt: number;     // epoch milliseconds: after this the session counts as signed out
}

const KEY = 'paywatch.session';
const NOTICE_KEY = 'paywatch.notice';

export const EXPIRED_NOTICE = 'Your session has expired. Please sign in again.';
/** Fired on the window when the session ended without the user pressing "Sign out" (expired token, 401). */
export const SESSION_ENDED_EVENT = 'paywatch:session-ended';

type ReadStorage = Pick<Storage, 'getItem'>;

/** The browser's sessionStorage, or null where there is none (unit tests in node). */
function browserStorage(): Storage | null {
  return typeof sessionStorage === 'undefined' ? null : sessionStorage;
}

/** The stored session, or null when there is none, it is damaged, or it has expired. */
export function loadSession(storage: ReadStorage | null = browserStorage(), now: number = Date.now()): Session | null {
  if (!storage) return null;
  try {
    const s = JSON.parse(storage.getItem(KEY) ?? 'null');
    const roleOk = s && (s.role === 'admin' || (s.role === 'customer' && Number.isInteger(s.customerId)));
    if (roleOk && typeof s.displayName === 'string' && typeof s.token === 'string' && s.token !== ''
        && typeof s.expiresAt === 'number' && Number.isFinite(s.expiresAt) && s.expiresAt > now) {
      return s as Session;
    }
  } catch { /* corrupt value: treat as signed out */ }
  return null;
}

export function saveSession(s: Session, storage: Pick<Storage, 'setItem'> | null = browserStorage()) {
  storage?.setItem(KEY, JSON.stringify(s));
}

export function clearSession(storage: Pick<Storage, 'removeItem'> | null = browserStorage()) {
  storage?.removeItem(KEY);
}

/** Authorization header for every API call; nothing when nobody is signed in (or the session has expired). */
export function authHeaders(storage: ReadStorage | null = browserStorage(), now: number = Date.now()): Record<string, string> {
  const s = loadSession(storage, now);
  return s ? { Authorization: `Bearer ${s.token}` } : {};
}

/**
 * The server said 401 (or the token ran out): forget the session, leave a note for the sign-in page,
 * and tell the app (AuthContext listens) so it shows the sign-in page.
 */
export function endSession(
  notice: string = EXPIRED_NOTICE,
  storage: Pick<Storage, 'removeItem' | 'setItem'> | null = browserStorage(),
  target: Pick<EventTarget, 'dispatchEvent'> | null = typeof window === 'undefined' ? null : window,
) {
  clearSession(storage);
  storage?.setItem(NOTICE_KEY, notice);
  target?.dispatchEvent(new Event(SESSION_ENDED_EVENT));
}

/** The note left by endSession, for the sign-in page. Reading does not remove it (React may render twice). */
export function peekNotice(storage: ReadStorage | null = browserStorage()): string | null {
  return storage?.getItem(NOTICE_KEY) ?? null;
}

export function clearNotice(storage: Pick<Storage, 'removeItem'> | null = browserStorage()) {
  storage?.removeItem(NOTICE_KEY);
}

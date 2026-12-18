import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError, NOT_ALLOWED } from './client';
import { EXPIRED_NOTICE, loadSession, peekNotice, saveSession, SESSION_ENDED_EVENT, type Session } from '../auth/session';

const session: Session = { role: 'customer', customerId: 4, displayName: 'Bob Demo', token: 'TOKEN-XYZ', expiresAt: Date.now() + 3_600_000 };

const memory = () => {
  const m = new Map<string, string>();
  return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k) };
};

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', 'X-Correlation-Id': 'cid-1' } });

let store: ReturnType<typeof memory>;
let ended: number;

beforeEach(() => {
  store = memory();
  ended = 0;
  vi.stubGlobal('sessionStorage', store);
  vi.stubGlobal('window', { dispatchEvent: (e: Event) => { if (e.type === SESSION_ENDED_EVENT) ended++; return true; } });
});
afterEach(() => vi.unstubAllGlobals());

function fetchReturning(res: Response) {
  const fn = vi.fn(async () => res);
  vi.stubGlobal('fetch', fn);
  return fn;
}

describe('api wrapper and the session', () => {
  it('sends the Bearer token, and a JSON body on POST', async () => {
    saveSession(session);
    const fn = fetchReturning(json(201, { id: 1 }));
    await api.post('/api/v1/customers', { fullName: 'A', email: 'a@b.c', initialPassword: 'password-1' });
    const [url, init] = fn.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toMatch(/\/api\/v1\/customers$/);
    expect(init.method).toBe('POST');
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer TOKEN-XYZ');
    expect(headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(init.body as string)).toEqual({ fullName: 'A', email: 'a@b.c', initialPassword: 'password-1' });
  });

  it('sends no Authorization header when nobody is signed in (login)', async () => {
    const fn = fetchReturning(json(200, { token: 't' }));
    await api.post('/api/v1/auth/login', { username: 'admin', password: 'x' });
    expect((fn.mock.calls[0] as unknown as [string, RequestInit])[1].headers).not.toHaveProperty('Authorization');
  });

  it('a 401 clears the session, leaves the "expired" note and tells the app', async () => {
    saveSession(session);
    fetchReturning(json(401, { title: 'Authentication required' }));
    await expect(api.get('/api/v1/customers/4/accounts')).rejects.toMatchObject({ message: EXPIRED_NOTICE });
    expect(loadSession()).toBeNull();
    expect(peekNotice()).toBe('Your session has expired. Please sign in again.');
    expect(ended).toBe(1);
  });

  it('a 401 from the login call itself is just a failed login: the session is not touched', async () => {
    saveSession(session);
    fetchReturning(json(401, { title: 'Invalid credentials' }));
    const error = await api.post('/api/v1/auth/login', { username: 'a', password: 'b' }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).meta?.status).toBe(401);
    expect(loadSession()).not.toBeNull();
    expect(ended).toBe(0);
  });

  it('a 403 gives the friendly text and keeps the session', async () => {
    saveSession(session);
    fetchReturning(json(403, { title: 'Access denied', detail: 'You are not allowed to do this.', reason: 'ACCESS_DENIED' }));
    await expect(api.get('/api/v1/customers/9/accounts')).rejects.toMatchObject({ message: 'You are not allowed to see this.' });
    expect(NOT_ALLOWED).toBe('You are not allowed to see this.');
    expect(loadSession()).not.toBeNull();
    expect(ended).toBe(0);
  });

  it('other errors keep the server text', async () => {
    fetchReturning(json(409, { detail: 'A customer with this email already exists' }));
    await expect(api.post('/api/v1/customers', {})).rejects.toMatchObject({ message: 'A customer with this email already exists' });
  });
});

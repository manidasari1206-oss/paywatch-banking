import { describe, expect, it, vi } from 'vitest';
import {
  authHeaders, clearNotice, clearSession, endSession, EXPIRED_NOTICE, loadSession, peekNotice, saveSession,
  SESSION_ENDED_EVENT, type Session,
} from './session';

const memory = () => {
  const m = new Map<string, string>();
  return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k) };
};

const NOW = 1_800_000_000_000;
const customer: Session = { role: 'customer', customerId: 4, displayName: 'Bob Demo', token: 'TOKEN-ABC', expiresAt: NOW + 30 * 60_000 };

describe('authHeaders', () => {
  it('sends the Bearer token when somebody is signed in', () => {
    const s = memory();
    saveSession(customer, s);
    expect(authHeaders(s, NOW)).toEqual({ Authorization: 'Bearer TOKEN-ABC' });
  });

  it('sends nothing when nobody is signed in', () => {
    expect(authHeaders(memory(), NOW)).toEqual({});
    expect(authHeaders(null, NOW)).toEqual({});   // no storage at all
  });

  it('sends nothing once the session has expired', () => {
    const s = memory();
    saveSession(customer, s);
    expect(authHeaders(s, customer.expiresAt)).toEqual({});        // exactly at expiry counts as expired
    expect(authHeaders(s, customer.expiresAt + 1)).toEqual({});
  });

  it('stops after sign-out', () => {
    const s = memory();
    saveSession(customer, s);
    clearSession(s);
    expect(authHeaders(s, NOW)).toEqual({});
  });
});

describe('loadSession', () => {
  it('returns a valid session', () => {
    const s = memory();
    saveSession(customer, s);
    expect(loadSession(s, NOW)).toEqual(customer);
  });

  it('treats an expired session as signed out', () => {
    const s = memory();
    saveSession(customer, s);
    expect(loadSession(s, customer.expiresAt + 1)).toBeNull();
  });

  it('refuses a session without a token or without an expiry time (for example one saved by the old demo sign-in)', () => {
    const s = memory();
    s.setItem('paywatch.session', JSON.stringify({ role: 'customer', customerId: 4, displayName: 'Bob Demo' }));
    expect(loadSession(s, NOW)).toBeNull();
    s.setItem('paywatch.session', JSON.stringify({ ...customer, token: '' }));
    expect(loadSession(s, NOW)).toBeNull();
    s.setItem('paywatch.session', JSON.stringify({ ...customer, expiresAt: 'tomorrow' }));
    expect(loadSession(s, NOW)).toBeNull();
  });
});

describe('endSession (the server said 401)', () => {
  it('forgets the session, leaves the note for the sign-in page and tells the app', () => {
    const s = memory();
    saveSession(customer, s);
    const target = { dispatchEvent: vi.fn(() => true) };
    endSession(EXPIRED_NOTICE, s, target);
    expect(loadSession(s, NOW)).toBeNull();
    expect(peekNotice(s)).toBe('Your session has expired. Please sign in again.');
    expect(target.dispatchEvent).toHaveBeenCalledTimes(1);
    expect((target.dispatchEvent.mock.calls[0] as unknown as [Event])[0].type).toBe(SESSION_ENDED_EVENT);
    clearNotice(s);
    expect(peekNotice(s)).toBeNull();
  });
});

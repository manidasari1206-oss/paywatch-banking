import { describe, expect, it } from 'vitest';
import { resolveRoute, SIGN_IN } from './routes';
import { loadSession, saveSession, clearSession, type Session } from './session';

const inAnHour = Date.now() + 3_600_000;
const customer: Session = { role: 'customer', customerId: 3, displayName: 'Asha Rao', token: 't-customer', expiresAt: inAnHour };
const admin: Session = { role: 'admin', displayName: 'Admin', token: 't-admin', expiresAt: inAnHour };

describe('role routing', () => {
  it('sends a signed-out visitor to the sign-in page, whatever address was typed', () => {
    for (const hash of ['', '#/', '#/customer/send', '#/admin/reconciliation']) {
      expect(resolveRoute(null, hash)).toBe(SIGN_IN);
    }
  });

  it('lets a customer open customer pages only', () => {
    expect(resolveRoute(customer, '#/customer/send')).toBe('/customer/send');
    expect(resolveRoute(customer, '#/customer/statements')).toBe('/customer/statements');
    expect(resolveRoute(customer, '#/admin/reconciliation')).toBe('/customer/dashboard');
    expect(resolveRoute(customer, '#/admin/accounts')).toBe('/customer/dashboard');
  });

  it('lets an admin open admin pages only', () => {
    expect(resolveRoute(admin, '#/admin/reconciliation')).toBe('/admin/reconciliation');
    expect(resolveRoute(admin, '#/admin/notifications')).toBe('/admin/notifications');
    expect(resolveRoute(admin, '#/customer/send')).toBe('/admin/overview');
  });

  it('sends unknown pages and the sign-in address to the role home', () => {
    expect(resolveRoute(customer, '#/customer/nope')).toBe('/customer/dashboard');
    expect(resolveRoute(customer, '#/signin')).toBe('/customer/dashboard');
    expect(resolveRoute(admin, '#/signin')).toBe('/admin/overview');
    expect(resolveRoute(admin, '')).toBe('/admin/overview');
  });
});

describe('session storage', () => {
  const fake = () => {
    const m = new Map<string, string>();
    return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k) };
  };

  it('keeps and clears the session', () => {
    const s = fake();
    expect(loadSession(s)).toBeNull();
    saveSession(customer, s);
    expect(loadSession(s)).toEqual(customer);
    clearSession(s);
    expect(loadSession(s)).toBeNull();
  });

  it('ignores a damaged or hand-edited session', () => {
    const s = fake();
    s.setItem('paywatch.session', '{"role":"customer"}');          // customer without id
    expect(loadSession(s)).toBeNull();
    s.setItem('paywatch.session', '{"role":"root","displayName":"x"}');
    expect(loadSession(s)).toBeNull();
    s.setItem('paywatch.session', 'not json');
    expect(loadSession(s)).toBeNull();
  });
});

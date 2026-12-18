import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import type { LoginResponse } from '../types';
import { DEMO_NOTE, SignInForm } from '../SignInPage';
import { login, LOGIN_PATH, sessionFromLogin, WRONG_LOGIN } from './login';

const NOW = 1_800_000_000_000;
const customerAnswer: LoginResponse = { token: 'JWT-1', tokenType: 'Bearer', expiresInSeconds: 1800, role: 'CUSTOMER', customerId: 4, displayName: 'Bob Demo' };
const adminAnswer: LoginResponse = { token: 'JWT-2', tokenType: 'Bearer', expiresInSeconds: 1800, role: 'ADMIN', displayName: 'Admin' };

const failing = (status: number) => vi.fn(async () => {
  throw new ApiError(`HTTP ${status}`, { status, correlationId: null, retryAfterSeconds: null }, null);
});

describe('sessionFromLogin', () => {
  it('keeps the token, the role, the customer and the expiry time', () => {
    expect(sessionFromLogin(customerAnswer, NOW)).toEqual({
      role: 'customer', customerId: 4, displayName: 'Bob Demo', token: 'JWT-1', expiresAt: NOW + 1_800_000,
    });
  });

  it('has no customer id for the admin', () => {
    const s = sessionFromLogin(adminAnswer, NOW);
    expect(s.role).toBe('admin');
    expect(s.customerId).toBeUndefined();
  });
});

describe('login', () => {
  it('posts the username and password to the login endpoint and returns the session', async () => {
    const post = vi.fn(async () => ({ data: customerAnswer }));
    const result = await login('  bob@example.com ', 'secret-pw', post as never, NOW);
    expect(post).toHaveBeenCalledWith(LOGIN_PATH, { username: 'bob@example.com', password: 'secret-pw' });
    expect(result).toEqual({ ok: true, session: sessionFromLogin(customerAnswer, NOW) });
  });

  it('says "Wrong username or password" for a 401, whatever the reason was', async () => {
    const result = await login('nobody', 'x', failing(401) as never);
    expect(result).toEqual({ ok: false, message: 'Wrong username or password' });
    expect(WRONG_LOGIN).toBe('Wrong username or password');
    expect(WRONG_LOGIN).not.toMatch(/unknown|no such|not found|incorrect password/i);   // never says which one was wrong
  });

  it('has its own friendly text for too many attempts and for other trouble', async () => {
    expect(await login('a', 'b', failing(429) as never)).toMatchObject({ ok: false, message: expect.stringMatching(/Too many sign-in attempts/) });
    expect(await login('a', 'b', failing(503) as never)).toMatchObject({ ok: false, message: expect.stringMatching(/could not sign you in/) });
    const network = vi.fn(async () => { throw new TypeError('Failed to fetch'); });
    expect(await login('a', 'b', network as never)).toMatchObject({ ok: false });
  });
});

describe('SignInForm', () => {
  const props = { username: '', password: '', busy: false, error: null, notice: null,
    onUsername: () => {}, onPassword: () => {}, onSubmit: () => {} };

  it('is a username and password form with the demo note, and no customer dropdown', () => {
    const html = renderToStaticMarkup(<SignInForm {...props} />);
    expect(html).toContain('Username');
    expect(html).toContain('type="password"');
    expect(html).toContain(DEMO_NOTE);
    expect(DEMO_NOTE).toBe('Demo sign-in. Admin: username admin. Customers: their email. Demo passwords are in infra/.env');
    expect(html).not.toContain('<select');
  });

  it('disables the button while it waits and when a field is empty', () => {
    expect(renderToStaticMarkup(<SignInForm {...props} />)).toMatch(/<button type="submit" disabled/);
    expect(renderToStaticMarkup(<SignInForm {...props} username="a" password="b" />)).not.toMatch(/<button type="submit" disabled/);
    const busy = renderToStaticMarkup(<SignInForm {...props} username="a" password="b" busy />);
    expect(busy).toMatch(/<button type="submit" disabled/);
    expect(busy).toContain('Signing in…');
  });

  it('shows the failure and the "session expired" note', () => {
    const html = renderToStaticMarkup(<SignInForm {...props} error="Wrong username or password"
      notice="Your session has expired. Please sign in again." />);
    expect(html).toContain('Wrong username or password');
    expect(html).toContain('Your session has expired. Please sign in again.');
  });
});

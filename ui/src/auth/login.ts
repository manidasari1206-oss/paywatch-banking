import { api, ApiError } from '../api/client';
import type { LoginResponse } from '../types';
import type { Session } from './session';

export const LOGIN_PATH = '/api/v1/auth/login';

export const WRONG_LOGIN = 'Wrong username or password';

/** What the login answer means for the browser: who, which token, and when it stops being valid. */
export function sessionFromLogin(res: LoginResponse, now: number = Date.now()): Session {
  const admin = res.role === 'ADMIN';
  return {
    role: admin ? 'admin' : 'customer',
    ...(admin || res.customerId == null ? {} : { customerId: res.customerId }),
    displayName: res.displayName,
    token: res.token,
    expiresAt: now + res.expiresInSeconds * 1000,
  };
}

export type LoginResult = { ok: true; session: Session } | { ok: false; message: string };

type PostFn = <T>(path: string, body?: unknown) => Promise<{ data: T }>;

/**
 * Calls the login endpoint. A wrong user and a wrong password get the SAME text (the server does the same).
 * 429 (too many attempts) and other trouble get their own friendly text.
 */
export async function login(username: string, password: string, post: PostFn = api.post, now: number = Date.now()): Promise<LoginResult> {
  try {
    const { data } = await post<LoginResponse>(LOGIN_PATH, { username: username.trim(), password });
    return { ok: true, session: sessionFromLogin(data, now) };
  } catch (e) {
    const status = e instanceof ApiError ? e.meta?.status : null;
    if (status === 401) return { ok: false, message: WRONG_LOGIN };
    if (status === 429) return { ok: false, message: 'Too many sign-in attempts. Please wait a moment and try again.' };
    return { ok: false, message: 'We could not sign you in right now. Please try again in a moment.' };
  }
}

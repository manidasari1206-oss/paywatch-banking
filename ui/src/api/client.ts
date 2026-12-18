import { config } from '../config';
import type { ProblemDetail } from '../types';
import { authHeaders, endSession, EXPIRED_NOTICE } from '../auth/session';

// What every call remembers about the HTTP answer, so each page can show the correlation id.
export interface ResponseMeta {
  status: number;
  correlationId: string | null;
  retryAfterSeconds: number | null;
}

export class ApiError extends Error {
  constructor(message: string, readonly meta: ResponseMeta | null, readonly problem: ProblemDetail | null) {
    super(message);
  }
}

export interface ApiResult<T> { data: T; meta: ResponseMeta }

export const NOT_ALLOWED = 'You are not allowed to see this.';
// The only call that is made without a token. A 401 there just means "wrong username or password".
const LOGIN_PATH = '/api/v1/auth/login';

export function readMeta(res: Pick<Response, 'status' | 'headers'>): ResponseMeta {
  const retry = Number(res.headers.get('Retry-After'));
  return {
    status: res.status,
    correlationId: res.headers.get('X-Correlation-Id'),
    retryAfterSeconds: Number.isFinite(retry) && retry > 0 ? retry : null,
  };
}

export async function readBody(res: Response): Promise<unknown> {
  const text = await res.text();
  if (!text) return null;
  try { return JSON.parse(text); } catch { return null; }
}

export function describeProblem(status: number, problem: ProblemDetail | null): string {
  return problem?.detail ?? problem?.title ?? `HTTP ${status}`;
}

async function call<T>(method: 'GET' | 'POST', path: string, body?: unknown): Promise<ApiResult<T>> {
  let res: Response;
  try {
    res = await fetch(`${config.apiBaseUrl}${path}`, {
      method,
      headers: { Accept: 'application/json', ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}), ...authHeaders() },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    });
  } catch {
    throw new ApiError(`Cannot reach the gateway at ${config.apiBaseUrl}. Is it running?`, null, null);
  }
  const meta = readMeta(res);
  const answer = await readBody(res);
  if (!res.ok) {
    const problem = (answer as ProblemDetail | null) ?? null;
    if (res.status === 401 && path !== LOGIN_PATH) {
      endSession();   // the token is not (or no longer) accepted: forget it, the app shows the sign-in page
      throw new ApiError(EXPIRED_NOTICE, meta, problem);
    }
    if (res.status === 403) throw new ApiError(NOT_ALLOWED, meta, problem);
    throw new ApiError(describeProblem(res.status, problem), meta, problem);
  }
  return { data: answer as T, meta };
}

export const api = {
  get: <T>(path: string) => call<T>('GET', path),
  post: <T>(path: string, body?: unknown) => call<T>('POST', path, body),
};

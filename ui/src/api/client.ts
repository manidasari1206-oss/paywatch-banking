import { config } from '../config';
import type { ProblemDetail } from '../types';
import { authHeaders } from '../auth/session';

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

async function call<T>(method: 'GET' | 'POST', path: string): Promise<ApiResult<T>> {
  let res: Response;
  try {
    res = await fetch(`${config.apiBaseUrl}${path}`, { method, headers: { Accept: 'application/json', ...authHeaders() } });
  } catch {
    throw new ApiError(`Cannot reach the gateway at ${config.apiBaseUrl}. Is it running?`, null, null);
  }
  const meta = readMeta(res);
  const body = await readBody(res);
  if (!res.ok) {
    const problem = (body as ProblemDetail | null) ?? null;
    throw new ApiError(describeProblem(res.status, problem), meta, problem);
  }
  return { data: body as T, meta };
}

export const api = {
  get: <T>(path: string) => call<T>('GET', path),
  post: <T>(path: string) => call<T>('POST', path),
};

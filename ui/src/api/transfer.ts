import { config } from '../config';
import type { ProblemDetail, TransferRequest, TransferResponse } from '../types';
import { authHeaders, endSession } from '../auth/session';
import { readBody, readMeta } from './client';

export const MAX_ATTEMPTS = 3;
const MAX_WAIT_SECONDS = 30;       // never sleep longer than this, whatever Retry-After says
const BACKOFF_SECONDS = [1, 2];    // used when the server sends no Retry-After

// 502/503/504 = the gateway or banking could not answer right now. The same key makes a retry safe:
// if the first attempt did reach banking, the retry returns the stored answer instead of moving money twice.
const RETRYABLE_STATUS = new Set([502, 503, 504]);

export type Progress =
  | { kind: 'sending'; attempt: number; maxAttempts: number; key: string }
  | { kind: 'waiting'; attempt: number; maxAttempts: number; key: string; seconds: number; reason: string };

export type TransferOutcome =
  | { kind: 'success'; status: number; transfer: TransferResponse; correlationId: string | null; replay: boolean }
  // 4xx (not 429): the request itself is wrong, retrying would give the same answer
  | { kind: 'rejected'; status: number; problem: ProblemDetail | null; correlationId: string | null }
  | { kind: 'rate-limited'; retryAfterSeconds: number; problem: ProblemDetail | null; correlationId: string | null }
  // 401: the login is no longer valid. Final answer: never retried, never "gave up". Nothing reached the ledger; sign in and send again.
  | { kind: 'unauthorized'; correlationId: string | null }
  // every attempt failed with a retryable problem: the transfer MAY or may not have happened
  | { kind: 'gave-up'; attempts: number; reason: string; problem: ProblemDetail | null; correlationId: string | null };

export interface SubmitOptions {
  request: TransferRequest;
  key: string;                                   // created ONCE per user click by the caller
  fetchFn?: typeof fetch;
  sleep?: (ms: number) => Promise<void>;
  onProgress?: (p: Progress) => void;
  onUnauthorized?: () => void;                // default: end the session (the app then shows the sign-in page)
  maxAttempts?: number;
  timeoutMs?: number;
  baseUrl?: string;
}

const defaultSleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

export function newIdempotencyKey(): string {
  return crypto.randomUUID();
}

export async function submitTransfer(opts: SubmitOptions): Promise<TransferOutcome> {
  const {
    request, key, onProgress,
    fetchFn = (...args) => fetch(...args),
    sleep = defaultSleep,
    maxAttempts = MAX_ATTEMPTS,
    timeoutMs = 20_000,
    onUnauthorized = () => endSession(),
    baseUrl = config.apiBaseUrl,
  } = opts;

  let lastReason = '';
  let lastProblem: ProblemDetail | null = null;
  let lastCorrelation: string | null = null;

  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    onProgress?.({ kind: 'sending', attempt, maxAttempts, key });

    let retryAfter: number | null = null;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const res = await fetchFn(`${baseUrl}/api/v1/transfers`, {
        method: 'POST',
        // the SAME key on every attempt of this click
        headers: { 'Content-Type': 'application/json', Accept: 'application/json', 'Idempotency-Key': key, ...authHeaders() },
        body: JSON.stringify(request),
        signal: controller.signal,
      });
      const meta = readMeta(res);
      const body = await readBody(res);
      lastCorrelation = meta.correlationId ?? lastCorrelation;

      if (res.ok) {
        const transfer = body as TransferResponse;
        // Idempotent-Replay is not in the gateway's CORS exposed headers, so the browser may not see it.
        // A replay returns the ORIGINAL body, whose correlationId differs from this request's.
        const header = res.headers.get('Idempotent-Replay');
        const replay = header !== null
          ? header === 'true'
          : !!meta.correlationId && !!transfer?.correlationId && transfer.correlationId !== meta.correlationId;
        return { kind: 'success', status: res.status, transfer, correlationId: meta.correlationId, replay };
      }

      const problem = (body as ProblemDetail | null) ?? null;
      if (res.status === 401) {
        onUnauthorized();
        return { kind: 'unauthorized', correlationId: meta.correlationId };
      }
      if (res.status === 429) {
        return {
          kind: 'rate-limited', retryAfterSeconds: meta.retryAfterSeconds ?? 1, problem, correlationId: meta.correlationId,
        };
      }
      if (!RETRYABLE_STATUS.has(res.status)) {
        return { kind: 'rejected', status: res.status, problem, correlationId: meta.correlationId };
      }
      lastReason = problem?.title ?? `HTTP ${res.status}`;
      lastProblem = problem;
      retryAfter = meta.retryAfterSeconds;
    } catch (e) {
      // fetch rejects on network failure; our own abort means the timeout fired
      lastReason = e instanceof DOMException && e.name === 'AbortError'
        ? `no answer within ${Math.round(timeoutMs / 1000)} s (timeout)`
        : 'network error (gateway not reachable)';
      lastProblem = null;
    } finally {
      clearTimeout(timer);
    }

    if (attempt < maxAttempts) {
      const seconds = Math.min(retryAfter ?? BACKOFF_SECONDS[attempt - 1] ?? 2, MAX_WAIT_SECONDS);
      onProgress?.({ kind: 'waiting', attempt, maxAttempts, key, seconds, reason: lastReason });
      await sleep(seconds * 1000);
    }
  }
  return { kind: 'gave-up', attempts: maxAttempts, reason: lastReason, problem: lastProblem, correlationId: lastCorrelation };
}

import { describe, expect, it, vi } from 'vitest';
import { submitTransfer, type Progress } from './transfer';

const request = { fromAccount: 'ACC-1', toAccount: 'ACC-2', amount: 10 };
const transfer = { id: 7, status: 'COMPLETED', correlationId: 'c-1' };

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } });

function run(responses: Array<Response | Error>, extra: Record<string, unknown> = {}) {
  const fetchFn = vi.fn(async () => {
    const next = responses.shift()!;
    if (next instanceof Error) throw next;
    return next;
  });
  const sleep = vi.fn(async () => {});
  const events: Progress[] = [];
  const result = submitTransfer({
    request, key: 'KEY-1', fetchFn: fetchFn as unknown as typeof fetch, sleep, onProgress: (p) => events.push(p),
    baseUrl: 'http://gw', ...extra,
  });
  return { result, fetchFn, sleep, events };
}

const keysUsed = (fetchFn: ReturnType<typeof vi.fn>) =>
  fetchFn.mock.calls.map((c) => (c as unknown as [string, RequestInit])[1].headers as Record<string, string>)
    .map((h) => h['Idempotency-Key']);

describe('submitTransfer retry logic', () => {
  it('reuses the SAME key when it retries after a 503', async () => {
    const { result, fetchFn } = run([
      json(503, { title: 'Banking service unavailable' }, { 'Retry-After': '1' }),
      json(201, transfer, { 'X-Correlation-Id': 'c-1' }),
    ]);
    const outcome = await result;
    expect(outcome.kind).toBe('success');
    expect(fetchFn).toHaveBeenCalledTimes(2);
    expect(keysUsed(fetchFn)).toEqual(['KEY-1', 'KEY-1']);
  });

  it('retries a network error with the same key', async () => {
    const { result, fetchFn } = run([new TypeError('Failed to fetch'), json(201, transfer, { 'X-Correlation-Id': 'c-1' })]);
    expect((await result).kind).toBe('success');
    expect(keysUsed(fetchFn)).toEqual(['KEY-1', 'KEY-1']);
  });

  it('retries a timeout (abort) with the same key', async () => {
    const abort = new DOMException('aborted', 'AbortError');
    const { result, fetchFn, events } = run([abort, json(201, transfer, { 'X-Correlation-Id': 'c-1' })]);
    expect((await result).kind).toBe('success');
    expect(keysUsed(fetchFn)).toEqual(['KEY-1', 'KEY-1']);
    expect(events.find((e) => e.kind === 'waiting')).toMatchObject({ reason: expect.stringContaining('timeout') });
  });

  it('waits as long as Retry-After says', async () => {
    const { result, sleep } = run([json(503, {}, { 'Retry-After': '10' }), json(201, transfer)]);
    await result;
    expect(sleep).toHaveBeenCalledWith(10_000);
  });

  it('never retries a 4xx and returns the problem detail', async () => {
    const problem = { title: 'Unprocessable', detail: 'INSUFFICIENT_FUNDS' };
    for (const status of [400, 404, 409, 422]) {
      const { result, fetchFn, sleep } = run([json(status, problem, { 'X-Correlation-Id': 'c-9' })]);
      const outcome = await result;
      expect(outcome).toMatchObject({ kind: 'rejected', status, correlationId: 'c-9' });
      expect(fetchFn).toHaveBeenCalledTimes(1);
      expect(sleep).not.toHaveBeenCalled();
    }
  });

  it('gives up after 3 attempts, all with the same key', async () => {
    const { result, fetchFn, sleep } = run([json(503, {}), json(503, {}), json(503, {}), json(201, transfer)]);
    const outcome = await result;
    expect(outcome).toMatchObject({ kind: 'gave-up', attempts: 3 });
    expect(fetchFn).toHaveBeenCalledTimes(3);
    expect(keysUsed(fetchFn)).toEqual(['KEY-1', 'KEY-1', 'KEY-1']);
    expect(sleep).toHaveBeenCalledTimes(2); // no wait after the last attempt
  });

  it('429 is not retried and reports how long to wait', async () => {
    const { result, fetchFn } = run([json(429, { title: 'Too many requests' }, { 'Retry-After': '1', 'X-Correlation-Id': 'c-2' })]);
    expect(await result).toMatchObject({ kind: 'rate-limited', retryAfterSeconds: 1, correlationId: 'c-2' });
    expect(fetchFn).toHaveBeenCalledTimes(1);
  });

  it('detects a replay from the header, or from a body that belongs to another request', async () => {
    const byHeader = await run([json(201, transfer, { 'Idempotent-Replay': 'true', 'X-Correlation-Id': 'c-1' })]).result;
    expect(byHeader).toMatchObject({ kind: 'success', replay: true });
    const byBody = await run([json(201, transfer, { 'X-Correlation-Id': 'other-request' })]).result;
    expect(byBody).toMatchObject({ kind: 'success', replay: true });
    const fresh = await run([json(201, transfer, { 'X-Correlation-Id': 'c-1' })]).result;
    expect(fresh).toMatchObject({ kind: 'success', replay: false });
  });

  it('tells the caller what is happening while it retries', async () => {
    const { result, events } = run([json(503, {}), json(201, transfer)]);
    await result;
    expect(events.map((e) => e.kind)).toEqual(['sending', 'waiting', 'sending']);
  });
});

describe('submitTransfer and the login (401 / 403)', () => {
  it('a 401 is a final answer: not retried, not "gave up", the session callback runs once', async () => {
    const onUnauthorized = vi.fn();
    const { result, fetchFn, sleep } = run([json(401, { title: 'Authentication required' }, { 'X-Correlation-Id': 'c-9' })], { onUnauthorized });
    const outcome = await result;
    expect(outcome).toEqual({ kind: 'unauthorized', correlationId: 'c-9' });
    expect(fetchFn).toHaveBeenCalledTimes(1);
    expect(sleep).not.toHaveBeenCalled();
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });

  it('a 401 after a 503 retry is still final (the same key was used, nothing more is sent)', async () => {
    const { result, fetchFn } = run([json(503, { title: 'down' }), json(401, { title: 'Authentication required' })], { onUnauthorized: () => {} });
    expect((await result).kind).toBe('unauthorized');
    expect(fetchFn).toHaveBeenCalledTimes(2);
    expect(keysUsed(fetchFn)).toEqual(['KEY-1', 'KEY-1']);
  });

  it('a 403 is a rejection, never retried', async () => {
    const { result, fetchFn } = run([json(403, { reason: 'ACCESS_DENIED' })]);
    const outcome = await result;
    expect(outcome).toMatchObject({ kind: 'rejected', status: 403 });
    expect(fetchFn).toHaveBeenCalledTimes(1);
  });
});

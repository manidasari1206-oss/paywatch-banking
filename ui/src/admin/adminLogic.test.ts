import { describe, expect, it } from 'vitest';
import {
  coversToday, filterDiscrepancies, filterTransfers, ledgerCheck, notificationCounts, openByType, runHistory,
  subject, transfersTodayByStatus,
} from './adminLogic';
import type { Discrepancy, Notification, ReconRun, TransferResponse } from '../types';

const t = (id: number, from: string, to: string, status: string, createdAt: string): TransferResponse => ({
  id, fromAccount: from, toAccount: to, amount: 1, note: null, status, failureReason: null, journalEntryId: null,
  correlationId: `c-${id}`, createdAt,
});
const d = (id: number, type: string, status: 'OPEN' | 'RESOLVED', extra: Partial<Discrepancy> = {}): Discrepancy => ({
  id, type, discrepancyKey: `${type}:${id}`, transferId: null, account: null, expected: null, actual: null, details: null,
  status, firstSeenRunId: 1, lastSeenAt: '2026-12-16T10:00:00Z', resolvedAt: null, ...extra,
});

const transfers = [
  t(5, 'ACC-1', 'ACC-2', 'COMPLETED', '2026-12-16T15:00:00'),
  t(4, 'ACC-3', 'ACC-1', 'REJECTED', '2026-12-16T09:00:00'),
  t(3, 'ACC-2', 'ACC-3', 'COMPLETED', '2026-12-15T23:30:00'),
  t(2, 'ACC-1', 'ACC-3', 'FAILED', '2026-12-14T12:00:00'),
];

describe('transfer filters', () => {
  const none = { account: '', status: '', from: '', to: '' };
  it('account matches sender or receiver, ignoring case', () => {
    expect(filterTransfers(transfers, { ...none, account: 'acc-1' }).map((x) => x.id)).toEqual([5, 4, 2]);
  });
  it('status', () => {
    expect(filterTransfers(transfers, { ...none, status: 'COMPLETED' }).map((x) => x.id)).toEqual([5, 3]);
  });
  it('date range is inclusive on both days', () => {
    expect(filterTransfers(transfers, { ...none, from: '2026-12-15', to: '2026-12-15' }).map((x) => x.id)).toEqual([3]);
    expect(filterTransfers(transfers, { ...none, from: '2026-12-15' }).map((x) => x.id)).toEqual([5, 4, 3]);
    expect(filterTransfers(transfers, { ...none, to: '2026-12-14' }).map((x) => x.id)).toEqual([2]);
  });
  it('filters combine', () => {
    expect(filterTransfers(transfers, { account: 'ACC-3', status: 'COMPLETED', from: '', to: '' }).map((x) => x.id)).toEqual([3]);
  });
});

describe('overview KPIs', () => {
  const now = new Date('2026-12-16T18:00:00');
  it('counts today\'s transfers per status', () => {
    expect(transfersTodayByStatus(transfers, now)).toEqual({ COMPLETED: 1, REJECTED: 1, FAILED: 0 });
  });
  it('knows whether the loaded list reaches back before today', () => {
    expect(coversToday(transfers, 4, now)).toBe(true);              // everything loaded
    expect(coversToday(transfers.slice(0, 2), 4, now)).toBe(false); // only today's rows loaded, older ones may follow
    expect(coversToday(transfers.slice(0, 3), 4, now)).toBe(true);  // oldest loaded row is from yesterday
  });
  it('counts OPEN discrepancies by type, most frequent first', () => {
    const list = [d(1, 'MISSING_EVENT', 'OPEN'), d(2, 'MISMATCH', 'OPEN'), d(3, 'MISSING_EVENT', 'OPEN'), d(4, 'MISMATCH', 'RESOLVED')];
    expect(openByType(list)).toEqual([['MISSING_EVENT', 2], ['MISMATCH', 1]]);
  });
  it('run history is oldest first and capped', () => {
    const runs = [3, 2, 1].map((id) => ({ id }) as ReconRun);
    expect(runHistory(runs, 2).map((r) => r.id)).toEqual([2, 3]);
  });
});

describe('notification monitor', () => {
  const n = (id: number) => ({ id }) as Notification;
  it('counts and flags a capped result', () => {
    expect(notificationCounts([n(1), n(2)], [n(3)], 200)).toEqual({ sent: 2, suppressed: 1, capped: false });
    expect(notificationCounts([n(1), n(2)], [], 2).capped).toBe(true);
  });
});

describe('discrepancy helpers', () => {
  it('ledger check reads open BALANCE_DRIFT findings only', () => {
    const list = [d(1, 'BALANCE_DRIFT', 'OPEN', { account: 'ACC-1001' }), d(2, 'BALANCE_DRIFT', 'RESOLVED', { account: 'ACC-1002' })];
    expect(ledgerCheck({ accountNumber: 'ACC-1001' }, list)).toBe('DRIFT');
    expect(ledgerCheck({ accountNumber: 'ACC-1002' }, list)).toBe('OK');
    expect(ledgerCheck({ accountNumber: 'ACC-9' }, list)).toBe('OK');
  });
  it('filters by status and type, and names the subject', () => {
    const list = [d(1, 'MISMATCH', 'OPEN', { transferId: 7, account: 'ACC-1' }), d(2, 'UNBALANCED_LEDGER', 'RESOLVED')];
    expect(filterDiscrepancies(list, 'OPEN', '').map((x) => x.id)).toEqual([1]);
    expect(filterDiscrepancies(list, '', 'UNBALANCED_LEDGER').map((x) => x.id)).toEqual([2]);
    expect(subject(list[0])).toBe('transfer 7 · ACC-1');
    expect(subject(list[1])).toBe('whole ledger');
    expect(subject(d(3, 'BALANCE_DRIFT', 'OPEN', { account: 'ACC-5' }))).toBe('account ACC-5');
  });
});

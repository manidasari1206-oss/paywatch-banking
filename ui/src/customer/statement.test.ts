import { describe, expect, it } from 'vitest';
import { applyFilters, friendlyDescription, totalsByDay, withRunningBalance } from './statement';
import type { StatementLine } from '../types';

const line = (lineId: number, direction: 'CREDIT' | 'DEBIT', amount: number, createdAt: string, description = 'x'): StatementLine =>
  ({ lineId, journalEntryId: lineId, entryType: 'TRANSFER', direction, amount, description, createdAt });

// newest first, as the API returns them. Current balance 80: 100 deposit, -30 transfer, +10 received
const lines = [
  line(3, 'CREDIT', 10, '2026-12-16T10:00:00', 'Transfer ACC-2000 -> ACC-1008'),
  line(2, 'DEBIT', 30, '2026-12-15T10:00:00', 'Transfer ACC-1008 -> ACC-2001'),
  line(1, 'CREDIT', 100, '2026-12-15T09:00:00', 'Cash deposit'),
];

describe('statement helpers', () => {
  it('computes the running balance backwards from the current balance', () => {
    const rows = withRunningBalance(lines, 80);
    expect(rows.map((r) => r.balanceAfter)).toEqual([80, 70, 100]);
    expect(rows.map((r) => r.signed)).toEqual([10, -30, 100]);
  });

  it('masks account numbers in descriptions', () => {
    expect(friendlyDescription('Transfer ACC-1008 -> ACC-2001')).toBe('Transfer •••• 1008 → •••• 2001');
    expect(friendlyDescription(null)).toBe('');
  });

  it('filters by text, direction and date', () => {
    const rows = withRunningBalance(lines, 80);
    const none = { search: '', direction: '' as const, from: '', to: '' };
    expect(applyFilters(rows, none)).toHaveLength(3);
    expect(applyFilters(rows, { ...none, search: 'deposit' }).map((r) => r.lineId)).toEqual([1]);
    expect(applyFilters(rows, { ...none, direction: 'DEBIT' }).map((r) => r.lineId)).toEqual([2]);
    expect(applyFilters(rows, { ...none, from: '2026-12-16' }).map((r) => r.lineId)).toEqual([3]);
    expect(applyFilters(rows, { ...none, to: '2026-12-15' }).map((r) => r.lineId)).toEqual([2, 1]);
  });

  it('totals money in and out per day, oldest first', () => {
    const days = totalsByDay(withRunningBalance(lines, 80));
    expect(days).toEqual([
      { day: '2026-12-15', moneyIn: 100, moneyOut: 30 },
      { day: '2026-12-16', moneyIn: 10, moneyOut: 0 },
    ]);
  });
});

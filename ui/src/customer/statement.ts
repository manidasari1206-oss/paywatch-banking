import type { StatementLine } from '../types';
import { maskAccount } from '../components/format';

export interface StatementRow extends StatementLine {
  signed: number;          // +amount for money in, -amount for money out
  balanceAfter: number;    // running balance after this line
}

const signed = (l: StatementLine) => (l.direction === 'CREDIT' ? l.amount : -l.amount);

/**
 * The API gives lines newest first but no running balance. The newest line leaves the account at its current
 * balance; going back in time, the balance before a line is the balance after it minus what the line did.
 * Only correct when `lines` starts at the newest entry (page 0).
 */
export function withRunningBalance(lines: StatementLine[], currentBalance: number): StatementRow[] {
  let after = currentBalance;
  return lines.map((l) => {
    const row = { ...l, signed: signed(l), balanceAfter: Math.round(after * 100) / 100 };
    after -= row.signed;
    return row;
  });
}

/** Account numbers in a description are masked for display: "Transfer ACC-1008 -> ACC-1009". */
export function friendlyDescription(text: string | null): string {
  if (!text) return '';
  return text.replace(/\b[A-Za-z]{2,}-\d{3,}\b/g, (m) => maskAccount(m)).replace('->', '→');
}

export interface Filters { search: string; direction: '' | 'CREDIT' | 'DEBIT'; from: string; to: string }

export function applyFilters(rows: StatementRow[], f: Filters): StatementRow[] {
  const q = f.search.trim().toLowerCase();
  const from = f.from ? new Date(`${f.from}T00:00:00`).getTime() : null;
  const to = f.to ? new Date(`${f.to}T23:59:59.999`).getTime() : null;
  return rows.filter((r) => {
    const t = new Date(r.createdAt).getTime();
    return (!q || friendlyDescription(r.description).toLowerCase().includes(q) || String(r.amount).includes(q))
      && (!f.direction || r.direction === f.direction)
      && (from === null || t >= from) && (to === null || t <= to);
  });
}

export interface DayTotals { day: string; moneyIn: number; moneyOut: number }

/** Money in / out per calendar day (local time), oldest first, at most the last `maxDays` days that have entries. */
export function totalsByDay(rows: StatementRow[], maxDays = 10): DayTotals[] {
  const days = new Map<string, DayTotals>();
  for (const r of rows) {
    const d = new Date(r.createdAt);
    const day = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    const t = days.get(day) ?? { day, moneyIn: 0, moneyOut: 0 };
    if (r.direction === 'CREDIT') t.moneyIn += r.amount; else t.moneyOut += r.amount;
    days.set(day, t);
  }
  return [...days.values()].sort((a, b) => a.day.localeCompare(b.day)).slice(-maxDays);
}

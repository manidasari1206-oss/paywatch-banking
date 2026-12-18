import type { Account, Discrepancy, Notification, ReconRun, TransferResponse } from '../types';

// Pure helpers behind the admin screens (filters and KPI maths), so they can be tested without a browser.

export interface TransferFilters { account: string; status: string; from: string; to: string }

/** `from` / `to` are yyyy-mm-dd (local days, both inclusive). Account matches sender or receiver. */
export function filterTransfers(list: TransferResponse[], f: TransferFilters): TransferResponse[] {
  const account = f.account.trim().toLowerCase();
  const from = f.from ? new Date(`${f.from}T00:00:00`).getTime() : null;
  const to = f.to ? new Date(`${f.to}T23:59:59.999`).getTime() : null;
  return list.filter((t) => {
    const at = new Date(t.createdAt).getTime();
    return (!account || t.fromAccount.toLowerCase() === account || t.toAccount.toLowerCase() === account)
      && (!f.status || t.status === f.status)
      && (from === null || at >= from) && (to === null || at <= to);
  });
}

export function startOfToday(now: Date = new Date()): number {
  return new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
}

/** Transfers created today (local time), counted per status. Needs the newest transfers first. */
export function transfersTodayByStatus(list: TransferResponse[], now: Date = new Date()): Record<string, number> {
  const start = startOfToday(now);
  const counts: Record<string, number> = { COMPLETED: 0, REJECTED: 0, FAILED: 0 };
  for (const t of list) {
    if (new Date(t.createdAt).getTime() >= start) counts[t.status] = (counts[t.status] ?? 0) + 1;
  }
  return counts;
}

/** The newest-first list reaches back before today, so counting "today" from it is complete. */
export function coversToday(list: TransferResponse[], totalElements: number, now: Date = new Date()): boolean {
  if (list.length >= totalElements) return true;
  const oldest = list[list.length - 1];
  return !!oldest && new Date(oldest.createdAt).getTime() < startOfToday(now);
}

export function openByType(discrepancies: Discrepancy[]): Array<[string, number]> {
  const counts = new Map<string, number>();
  for (const d of discrepancies) if (d.status === 'OPEN') counts.set(d.type, (counts.get(d.type) ?? 0) + 1);
  return [...counts.entries()].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
}

/** Runs come newest first; the history chart wants the last `max` runs, oldest first. */
export function runHistory(runs: ReconRun[], max = 30): ReconRun[] {
  return runs.slice(0, max).reverse();
}

export function lastRun(runs: ReconRun[]): ReconRun | null {
  return runs[0] ?? null;
}

export interface NotificationCounts { sent: number; suppressed: number; capped: boolean }

/** The API returns at most `limit` rows per status, so a count equal to the limit means "at least". */
export function notificationCounts(sent: Notification[], suppressed: Notification[], limit: number): NotificationCounts {
  return { sent: sent.length, suppressed: suppressed.length, capped: sent.length >= limit || suppressed.length >= limit };
}

/**
 * The gateway does not expose banking's ledger summary (it is internal), so the ledger check is read from the
 * reconciliation findings: an OPEN BALANCE_DRIFT for the account means its balance disagrees with its ledger lines.
 */
export function ledgerCheck(account: Pick<Account, 'accountNumber'>, discrepancies: Discrepancy[]): 'OK' | 'DRIFT' {
  return discrepancies.some((d) => d.status === 'OPEN' && d.type === 'BALANCE_DRIFT' && d.account === account.accountNumber)
    ? 'DRIFT' : 'OK';
}

export function filterDiscrepancies(list: Discrepancy[], status: '' | 'OPEN' | 'RESOLVED', type: string): Discrepancy[] {
  return list.filter((d) => (!status || d.status === status) && (!type || d.type === type));
}

/** What a discrepancy is about, in one short phrase. */
export function subject(d: Discrepancy): string {
  if (d.transferId != null) return `transfer ${d.transferId}${d.account ? ` · ${d.account}` : ''}`;
  if (d.account) return `account ${d.account}`;
  return 'whole ledger';
}

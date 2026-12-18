// The currency always comes from the API (the account's currency); nothing is hardcoded.
export function money(n: number | null | undefined, currency?: string): string {
  if (n == null) return '';
  if (!currency) return n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(n);
  } catch {
    return `${n.toFixed(2)} ${currency}`; // not a known ISO code: still show what the API said
  }
}

export const when = (iso: string | null | undefined) => (iso ? new Date(iso).toLocaleString() : '');

/** "ACC-1008" -> "•••• 1008": customers see only the last 4 characters. */
export const maskAccount = (n: string) => `•••• ${n.slice(-4)}`;

/** Customer-facing reference number for a payment. */
export const reference = (id: number) => `PW${String(id).padStart(8, '0')}`;

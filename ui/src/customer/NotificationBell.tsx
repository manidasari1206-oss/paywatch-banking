import { useEffect, useState } from 'react';
import { useApi, useApiMany } from '../api/useApi';
import { when } from '../components/format';
import type { Account, Notification } from '../types';

const seenKey = (customerId: number) => `paywatch.alerts-seen.${customerId}`;

// The bell shows the customer's SENT alerts (the ones that were really delivered).
export function NotificationBell({ customerId }: { customerId: number }) {
  const [accounts] = useApi<Account[]>(`/api/v1/customers/${customerId}/accounts`);
  const paths = accounts.status === 'ok'
    ? accounts.data.map((a) => `/api/v1/notifications?account=${encodeURIComponent(a.accountNumber)}&status=SENT&limit=10`)
    : null;
  const [alerts, reload] = useApiMany<Notification[]>(paths);
  const [open, setOpen] = useState(false);
  const [seen, setSeen] = useState(() => localStorage.getItem(seenKey(customerId)) ?? '');

  const items = alerts.status === 'ok'
    ? alerts.data.flat().sort((a, b) => b.createdAt.localeCompare(a.createdAt)).slice(0, 10) : [];
  const unread = items.filter((n) => n.createdAt > seen).length;

  useEffect(() => {
    if (!open) return;
    reload();
    const newest = items[0]?.createdAt;
    if (newest) { localStorage.setItem(seenKey(customerId), newest); setSeen(newest); }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  return (
    <div className="bell">
      <button type="button" className="icon-btn" aria-expanded={open} aria-controls="bell-panel"
              aria-label={unread > 0 ? `Notifications, ${unread} new` : 'Notifications'} onClick={() => setOpen(!open)}>
        <svg width="22" height="22" viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2"
             strokeLinecap="round" strokeLinejoin="round">
          <path d="M6 9a6 6 0 1 1 12 0c0 6 2.500 7.500 2.500 7.500h-17S6 15 6 9Z" /><path d="M10 20a2 2 0 0 0 4 0" />
        </svg>
        {unread > 0 && <span className="badge-count" aria-hidden="true">{unread}</span>}
      </button>
      {open && (
        <div id="bell-panel" className="bell-panel card" role="region" aria-label="Notifications">
          <h2>Notifications</h2>
          {alerts.status === 'loading' && items.length === 0 && <p role="status">Loading…</p>}
          {alerts.status === 'error' && <p role="alert">We could not load your notifications right now.</p>}
          {alerts.status !== 'loading' && alerts.status !== 'error' && items.length === 0 && <p>No notifications yet.</p>}
          <ul>{items.map((n) => (
            <li key={n.id}><span>{n.message}</span><span className="muted">{when(n.createdAt)}</span></li>
          ))}</ul>
        </div>
      )}
    </div>
  );
}

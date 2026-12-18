import type { Role, Session } from './session';

// Which pages each role may open. The role decides the area; anything else is redirected.
export const CUSTOMER_PAGES = ['dashboard', 'send', 'statements', 'loans', 'deposits', 'offers'] as const;
export const ADMIN_PAGES = ['overview', 'reconciliation', 'transfers', 'notifications', 'accounts', 'system'] as const;

export const HOME: Record<Role, string> = { customer: '/customer/dashboard', admin: '/admin/overview' };

const PAGES: Record<Role, readonly string[]> = { customer: CUSTOMER_PAGES, admin: ADMIN_PAGES };

export const SIGN_IN = '/signin';

/** Turns the address in the browser into the page to show: signed out -> sign-in, wrong area -> own home. */
export function resolveRoute(session: Session | null, hashPath: string): string {
  const path = hashPath.replace(/^#/, '') || '/';
  if (!session) return SIGN_IN;
  const [, area, page] = path.split('/');
  if (area === session.role && PAGES[session.role].includes(page ?? '')) return path.split('?')[0];
  return HOME[session.role];
}

import { useEffect, useState, type ReactNode } from 'react';
import { ADMIN_PAGES, CUSTOMER_PAGES, HOME, SIGN_IN, resolveRoute } from './auth/routes';
import { useAuth } from './auth/AuthContext';
import { AccountsAdminPage } from './admin/AccountsAdminPage';
import { NotificationsMonitorPage } from './admin/NotificationsMonitorPage';
import { OverviewPage } from './admin/OverviewPage';
import { ReconciliationPage } from './admin/ReconciliationPage';
import { SystemPage } from './admin/SystemPage';
import { TransfersPage } from './admin/TransfersPage';
import { DepositsPage, LoansPage, OffersPage } from './customer/PromoPages';
import { Logo } from './components/Logo';
import { DashboardPage } from './customer/DashboardPage';
import { NotificationBell } from './customer/NotificationBell';
import { SendMoneyPage } from './customer/SendMoneyPage';
import { StatementsPage } from './customer/StatementsPage';
import { SignInPage } from './SignInPage';
import { applyTheme, initialTheme, type Theme } from './theme';

const LABELS: Record<string, string> = {
  dashboard: 'Dashboard', send: 'Send money', statements: 'Statements', loans: 'Loans', deposits: 'Deposits',
  offers: 'Offers', overview: 'Overview', reconciliation: 'Reconciliation', transfers: 'Transfers',
  notifications: 'Notifications', accounts: 'Accounts', system: 'System',
};

const VIEWS: Record<string, () => ReactNode> = {
  '/customer/dashboard': () => <DashboardPage />,
  '/customer/send': () => <SendMoneyPage />,
  '/customer/statements': () => <StatementsPage />,
  '/customer/loans': () => <LoansPage />,
  '/customer/offers': () => <OffersPage />,
  '/customer/deposits': () => <DepositsPage />,
  '/admin/overview': () => <OverviewPage />,
  '/admin/reconciliation': () => <ReconciliationPage />,
  '/admin/transfers': () => <TransfersPage />,
  '/admin/notifications': () => <NotificationsMonitorPage />,
  '/admin/accounts': () => <AccountsAdminPage />,
  '/admin/system': () => <SystemPage />,
};

export function App() {
  const { session, signOut } = useAuth();
  const [hash, setHash] = useState(window.location.hash);
  const [theme, setTheme] = useState<Theme>(initialTheme);

  useEffect(() => {
    const onHash = () => setHash(window.location.hash);
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);
  useEffect(() => applyTheme(theme), [theme]);

  // The role decides the area: wrong or unknown addresses are redirected.
  const route = resolveRoute(session, hash);
  useEffect(() => { document.title = `${LABELS[route.split('/')[2]] ?? 'Sign in'} – PayWatch`; }, [route]);
  useEffect(() => {
    if (window.location.hash !== `#${route}`) window.location.hash = `#${route}`;
  }, [route]);

  const toggle = (
    <button type="button" className="icon-btn" onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')}
            aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}>
      {theme === 'dark' ? '☀' : '☾'}
    </button>
  );

  if (!session || route === SIGN_IN) {
    return <><div className="theme-corner">{toggle}</div><SignInPage /></>;
  }

  const pages = session.role === 'customer' ? CUSTOMER_PAGES : ADMIN_PAGES;
  const View = VIEWS[route] ?? (() => null);

  return (
    <>
      <a href="#main" className="skip">Skip to content</a>
      <header className="no-print">
        <a className="brand" href={`#${HOME[session.role]}`}><Logo size={30} /><span>PayWatch</span></a>
        <nav aria-label="Main">
          {pages.map((p) => (
            <a key={p} href={`#/${session.role}/${p}`}
               aria-current={route === `/${session.role}/${p}` ? 'page' : undefined}>{LABELS[p]}</a>
          ))}
        </nav>
        <div className="header-tools">
          {session.role === 'customer' && <NotificationBell customerId={session.customerId!} />}
          {toggle}
          <span className="who">{session.displayName}</span>
          <button type="button" className="secondary" onClick={signOut}>Sign out</button>
        </div>
      </header>
      <main id="main" key={route}>{View()}</main>
      <footer className="no-print">
        <span className="muted">PayWatch Bank · demo application{session.role === 'admin' ? ' · admin console' : ''}</span>
      </footer>
    </>
  );
}

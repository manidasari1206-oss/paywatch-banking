import { useEffect, useState } from 'react';
import { useApi } from '../api/useApi';
import { useAuth } from '../auth/AuthContext';
import { Donut, StackedBars } from '../components/Charts';
import { money } from '../components/format';
import { usePageTitle } from '../components/Ui';
import type { Account } from '../types';
import { emi, fdMaturity, loanSummary, yearlyBreakdown } from './finance';

// Promo pages: client-side demo content. There is no loan or deposit backend.

export const DEMO_LABEL = 'Demo content - no loan or deposit backend';

function DemoBanner() {
  return <p className="demo-banner" role="note">{DEMO_LABEL}</p>;
}

function Slider({ id, label, value, min, max, step, onChange, shown }: {
  id: string; label: string; value: number; min: number; max: number; step: number;
  onChange: (v: number) => void; shown: string;
}) {
  return (
    <div className="slider">
      <label htmlFor={id}>{label}</label>
      <output htmlFor={id}>{shown}</output>
      <input id={id} type="range" min={min} max={max} step={step} value={value} onChange={(e) => onChange(Number(e.target.value))} />
    </div>
  );
}

/** The currency of the customer's first account (from the API); undefined until known: amounts then show no symbol. */
function useCurrency(): string | undefined {
  const { session } = useAuth();
  const [accounts] = useApi<Account[]>(`/api/v1/customers/${session!.customerId}/accounts`);
  return accounts.status === 'ok' ? accounts.data[0]?.currency : undefined;
}

// ---------- Loans ----------

const LOANS = [
  { id: 'home', name: 'Home loan', rate: 8.5, years: 20, amount: 250000, text: 'Buy or build a home. Sample rate from 8.50 % a year.' },
  { id: 'personal', name: 'Personal loan', rate: 11.5, years: 3, amount: 15000, text: 'For weddings, travel or anything else. Sample rate from 11.50 % a year.' },
  { id: 'car', name: 'Car loan', rate: 9.25, years: 5, amount: 30000, text: 'Drive home sooner. Sample rate from 9.25 % a year.' },
] as const;

export function LoansView({ currency }: { currency?: string }) {
  usePageTitle('Loans');
  const [amount, setAmount] = useState(50000);
  const [rate, setRate] = useState(9.5);
  const [months, setMonths] = useState(60);
  const f = (n: number) => money(n, currency);
  const summary = loanSummary(amount, rate, months);
  const years = yearlyBreakdown(amount, rate, months);
  const tenure = months % 12 === 0 ? `${months / 12} years` : `${months} months`;

  return (
    <section aria-labelledby="h-loans">
      <h1 id="h-loans">Loans</h1>
      <DemoBanner />
      <div className="cards">
        {LOANS.map((l) => (
          <article key={l.id} className="card">
            <h2>{l.name}</h2>
            <p className="big">{l.rate.toFixed(2)} %</p>
            <p className="muted">{l.text}</p>
            <button type="button" className="secondary"
                    onClick={() => { setRate(l.rate); setMonths(l.years * 12); setAmount(l.amount); }}>
              Try in the calculator
            </button>
          </article>
        ))}
      </div>

      <section className="card" aria-labelledby="h-emi">
        <h2 id="h-emi">EMI calculator</h2>
        <div className="calc">
          <div className="calc-inputs">
            <Slider id="loan-amount" label="Loan amount" value={amount} min={1000} max={1000000} step={1000} onChange={setAmount} shown={f(amount)} />
            <Slider id="loan-rate" label="Interest rate (a year)" value={rate} min={1} max={20} step={0.05} onChange={setRate} shown={`${rate.toFixed(2)} %`} />
            <Slider id="loan-months" label="Tenure" value={months} min={6} max={360} step={6} onChange={setMonths} shown={tenure} />
          </div>
          <div className="calc-result" aria-live="polite">
            <p className="muted">Monthly instalment (EMI)</p>
            <p className="big">{f(emi(amount, rate, months))}</p>
            <dl className="receipt-details">
              <dt>Principal</dt><dd>{f(summary.principal)}</dd>
              <dt>Total interest</dt><dd>{f(summary.interest)}</dd>
              <dt>Total payable</dt><dd>{f(summary.total)}</dd>
            </dl>
          </div>
          <Donut a={summary.principal} b={Math.max(summary.interest, 0)} labelA="Principal" labelB="Interest"
                 centre={`${summary.total ? Math.round((summary.interest / summary.total) * 100) : 0}% interest`} />
        </div>
        <h3>Repayment breakdown</h3>
        <StackedBars items={years.map((y) => ({ label: `Y${y.year}`, a: y.principalPaid, b: y.interestPaid }))}
                     nameA="Principal paid" nameB="Interest paid" format={f} />
        <div className="table-wrap"><table>
          <caption className="sr-only">Repayment breakdown per year</caption>
          <thead><tr><th>Year</th><th className="num">Principal paid</th><th className="num">Interest paid</th><th className="num">Balance left</th></tr></thead>
          <tbody>{years.map((y) => (
            <tr key={y.year}><td>{y.year}</td><td className="num">{f(y.principalPaid)}</td><td className="num">{f(y.interestPaid)}</td>
              <td className="num">{f(y.balance)}</td></tr>
          ))}</tbody>
        </table></div>
      </section>
    </section>
  );
}

export function LoansPage() { return <LoansView currency={useCurrency()} />; }

// ---------- Deposits ----------

const COMPOUNDING = [
  { label: 'Quarterly', n: 4 }, { label: 'Monthly', n: 12 }, { label: 'Half-yearly', n: 2 },
  { label: 'Yearly', n: 1 }, { label: 'Simple interest at maturity', n: 0 },
] as const;

export function DepositsView({ currency }: { currency?: string }) {
  usePageTitle('Deposits');
  const [principal, setPrincipal] = useState(20000);
  const [rate, setRate] = useState(7);
  const [years, setYears] = useState(3);
  const [n, setN] = useState(4);
  const f = (v: number) => money(v, currency);
  const result = fdMaturity(principal, rate, years, n);
  const growth = Array.from({ length: years }, (_, i) => {
    const r = fdMaturity(principal, rate, i + 1, n);
    return { label: `Y${i + 1}`, a: principal, b: r.interest };
  });

  return (
    <section aria-labelledby="h-fd">
      <h1 id="h-fd">Deposits</h1>
      <DemoBanner />
      <section className="card" aria-labelledby="h-fdc">
        <h2 id="h-fdc">Fixed deposit calculator</h2>
        <div className="calc">
          <div className="calc-inputs">
            <Slider id="fd-amount" label="Deposit amount" value={principal} min={1000} max={500000} step={1000} onChange={setPrincipal} shown={f(principal)} />
            <Slider id="fd-rate" label="Interest rate (a year)" value={rate} min={3} max={9} step={0.05} onChange={setRate} shown={`${rate.toFixed(2)} %`} />
            <Slider id="fd-years" label="Tenure" value={years} min={1} max={10} step={1} onChange={setYears} shown={`${years} ${years === 1 ? 'year' : 'years'}`} />
            <label>Interest is added
              <select value={n} onChange={(e) => setN(Number(e.target.value))}>
                {COMPOUNDING.map((c) => <option key={c.n} value={c.n}>{c.label}</option>)}
              </select>
            </label>
          </div>
          <div className="calc-result" aria-live="polite">
            <p className="muted">You get at maturity</p>
            <p className="big">{f(result.maturity)}</p>
            <dl className="receipt-details">
              <dt>You deposit</dt><dd>{f(principal)}</dd>
              <dt>Interest earned</dt><dd>{f(result.interest)}</dd>
            </dl>
          </div>
        </div>
        <h3>Growth year by year</h3>
        <StackedBars items={growth} nameA="Deposit" nameB="Interest earned" format={f} />
      </section>
    </section>
  );
}

export function DepositsPage() { return <DepositsView currency={useCurrency()} />; }

// ---------- Offers carousel ----------

const OFFERS = [
  { title: 'Zero fee on your first 10 payments', text: 'Send money to anyone at PayWatch Bank without any fee this month.', tag: 'Payments' },
  { title: 'Home loan rates from 8.50 %', text: 'Check what your instalment would be with our calculator.', tag: 'Loans' },
  { title: 'Fixed deposit: 7.00 % for 3 years', text: 'Lock in a rate and watch your savings grow.', tag: 'Deposits' },
  { title: 'Get alerts for every payment', text: 'Turn on notifications and never miss a credit or a debit.', tag: 'Security' },
] as const;

export function OffersView() {
  usePageTitle('Offers');
  const [i, setI] = useState(0);
  const [paused, setPaused] = useState(false);
  const go = (to: number) => setI((to + OFFERS.length) % OFFERS.length);

  useEffect(() => {
    const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    if (paused || reduced) return;
    const t = window.setInterval(() => setI((x) => (x + 1) % OFFERS.length), 6000);
    return () => window.clearInterval(t);
  }, [paused]);

  return (
    <section aria-labelledby="h-offers">
      <h1 id="h-offers">Offers</h1>
      <DemoBanner />
      <div className="carousel card" role="group" aria-roledescription="carousel" aria-label="Offers"
           onMouseEnter={() => setPaused(true)} onMouseLeave={() => setPaused(false)}
           onFocus={() => setPaused(true)} onBlur={() => setPaused(false)}
           onKeyDown={(e) => { if (e.key === 'ArrowRight') go(i + 1); if (e.key === 'ArrowLeft') go(i - 1); }}>
        <div role="group" aria-roledescription="slide" aria-label={`${i + 1} of ${OFFERS.length}`} aria-live="polite" className="slide">
          <span className="badge ok">{OFFERS[i].tag}</span>
          <h2>{OFFERS[i].title}</h2>
          <p>{OFFERS[i].text}</p>
        </div>
        <div className="carousel-controls">
          <button type="button" className="secondary" onClick={() => go(i - 1)} aria-label="Previous offer">‹</button>
          <span className="dots">{OFFERS.map((o, k) => (
            <button key={o.title} type="button" className={`dot-btn${k === i ? ' on' : ''}`} onClick={() => go(k)}
                    aria-label={`Show offer ${k + 1}`} aria-current={k === i ? 'true' : undefined} />
          ))}</span>
          <button type="button" className="secondary" onClick={() => go(i + 1)} aria-label="Next offer">›</button>
        </div>
      </div>
    </section>
  );
}

export function OffersPage() { return <OffersView />; }

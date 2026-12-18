// Calculators for the demo Loans and Deposits pages. Everything runs in the browser; no bank data is involved.

const round2 = (n: number) => Math.round(n * 100) / 100;

/** Monthly instalment (EMI) for a loan: P * r * (1+r)^n / ((1+r)^n - 1), r = monthly rate. */
export function emi(principal: number, annualRatePct: number, months: number): number {
  if (principal <= 0 || months <= 0) return 0;
  const r = annualRatePct / 12 / 100;
  if (r === 0) return round2(principal / months);
  const f = Math.pow(1 + r, months);
  return round2((principal * r * f) / (f - 1));
}

export interface LoanSummary { emi: number; total: number; interest: number; principal: number; months: number }

export function loanSummary(principal: number, annualRatePct: number, months: number): LoanSummary {
  const e = emi(principal, annualRatePct, months);
  const total = round2(e * months);
  return { emi: e, total, interest: round2(total - principal), principal, months };
}

export interface YearRow { year: number; principalPaid: number; interestPaid: number; balance: number }

/** Month-by-month repayment, summed per loan year (year 1 = months 1..12). */
export function yearlyBreakdown(principal: number, annualRatePct: number, months: number): YearRow[] {
  const e = emi(principal, annualRatePct, months);
  const r = annualRatePct / 12 / 100;
  const rows: YearRow[] = [];
  let balance = principal;
  for (let m = 1; m <= months; m++) {
    const interest = balance * r;
    // the last instalment clears whatever is left (rounding of the EMI)
    const principalPart = m === months ? balance : Math.min(e - interest, balance);
    balance -= principalPart;
    const year = Math.ceil(m / 12);
    const row = rows[year - 1] ?? (rows[year - 1] = { year, principalPaid: 0, interestPaid: 0, balance: 0 });
    row.principalPaid += principalPart;
    row.interestPaid += interest;
    row.balance = Math.max(balance, 0);
  }
  return rows.map((y) => ({ year: y.year, principalPaid: round2(y.principalPaid), interestPaid: round2(y.interestPaid), balance: round2(y.balance) }));
}

export interface DepositResult { maturity: number; interest: number }

/**
 * Fixed deposit maturity. compoundsPerYear = 4 for quarterly, 12 monthly, 2 half-yearly, 1 yearly;
 * 0 = simple interest paid at maturity.
 */
export function fdMaturity(principal: number, annualRatePct: number, years: number, compoundsPerYear: number): DepositResult {
  if (principal <= 0 || years <= 0) return { maturity: round2(Math.max(principal, 0)), interest: 0 };
  const rate = annualRatePct / 100;
  const maturity = compoundsPerYear === 0
    ? principal * (1 + rate * years)
    : principal * Math.pow(1 + rate / compoundsPerYear, compoundsPerYear * years);
  return { maturity: round2(maturity), interest: round2(maturity - principal) };
}

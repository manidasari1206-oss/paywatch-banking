import { describe, expect, it } from 'vitest';
import { emi, fdMaturity, loanSummary, yearlyBreakdown } from './finance';

describe('EMI', () => {
  it('matches the textbook value (100 000 at 12 % for 12 months = 8 884.88)', () => {
    expect(emi(100000, 12, 12)).toBe(8884.88);
  });

  it('is principal / months at 0 % and 0 for nonsense input', () => {
    expect(emi(12000, 0, 12)).toBe(1000);
    expect(emi(0, 10, 12)).toBe(0);
    expect(emi(1000, 10, 0)).toBe(0);
  });

  it('summary: total = EMI x months, interest = total - principal', () => {
    const s = loanSummary(100000, 12, 12);
    expect(s.total).toBeCloseTo(106618.56, 2);
    expect(s.interest).toBeCloseTo(6618.56, 2);
  });

  it('yearly breakdown repays exactly the principal and ends at zero', () => {
    const years = yearlyBreakdown(500000, 9.5, 60);
    expect(years).toHaveLength(5);
    const paid = years.reduce((s, y) => s + y.principalPaid, 0);
    expect(paid).toBeCloseTo(500000, 1);
    expect(years[4].balance).toBe(0);
    // early years pay more interest than late years
    expect(years[0].interestPaid).toBeGreaterThan(years[4].interestPaid);
    expect(years[0].balance).toBeGreaterThan(years[1].balance);
  });

  it('a 18-month loan has two loan years', () => {
    expect(yearlyBreakdown(10000, 8, 18)).toHaveLength(2);
  });
});

describe('fixed deposit', () => {
  it('compounds quarterly', () => {
    const r = fdMaturity(100000, 7, 1, 4);
    expect(r.maturity).toBeCloseTo(107185.9, 1);
    expect(r.interest).toBeCloseTo(7185.9, 1);
  });

  it('simple interest at maturity', () => {
    expect(fdMaturity(100000, 7, 2, 0)).toEqual({ maturity: 114000, interest: 14000 });
  });

  it('more frequent compounding earns a little more', () => {
    expect(fdMaturity(50000, 6.5, 5, 12).maturity).toBeGreaterThan(fdMaturity(50000, 6.5, 5, 1).maturity);
  });

  it('nothing to earn on no money or no time', () => {
    expect(fdMaturity(0, 7, 3, 4)).toEqual({ maturity: 0, interest: 0 });
    expect(fdMaturity(1000, 7, 0, 4)).toEqual({ maturity: 1000, interest: 0 });
  });
});

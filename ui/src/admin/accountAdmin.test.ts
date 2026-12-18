import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { accountsPath, createCustomer, customerBody, formError, openAccount, openAccountBody } from './accountAdmin';

describe('create-customer request', () => {
  it('has the field names of banking-service (fullName, email, initialPassword)', () => {
    expect(customerBody('  Nora New ', ' nora@example.com ', 'long-enough-1')).toEqual({
      ok: true, body: { fullName: 'Nora New', email: 'nora@example.com', initialPassword: 'long-enough-1' },
    });
  });

  it('refuses an empty name, a bad email and a short or too long password before calling the server', () => {
    expect(customerBody('', 'a@b.co', 'long-enough-1')).toMatchObject({ ok: false });
    expect(customerBody('N', 'not-an-email', 'long-enough-1')).toMatchObject({ ok: false });
    expect(customerBody('N', 'a@b.co', 'short')).toMatchObject({ ok: false });
    expect(customerBody('N', 'a@b.co', 'x'.repeat(73))).toMatchObject({ ok: false });
  });

  it('posts to /api/v1/customers', async () => {
    const post = vi.fn(async () => ({ data: { id: 9, fullName: 'Nora New', email: 'nora@example.com', createdAt: '' } }));
    const created = await createCustomer(post as never, { fullName: 'Nora New', email: 'nora@example.com', initialPassword: 'long-enough-1' });
    expect(post).toHaveBeenCalledWith('/api/v1/customers', { fullName: 'Nora New', email: 'nora@example.com', initialPassword: 'long-enough-1' });
    expect(created.id).toBe(9);
  });
});

describe('open-account request', () => {
  it('sends only the currency when the deposit is empty', () => {
    expect(openAccountBody('usd', '')).toEqual({ ok: true, body: { currency: 'USD' } });
    expect(openAccountBody('USD', '   ')).toEqual({ ok: true, body: { currency: 'USD' } });
  });

  it('sends initialDeposit as a number when given', () => {
    expect(openAccountBody('EUR', '75.50')).toEqual({ ok: true, body: { currency: 'EUR', initialDeposit: 75.5 } });
  });

  it('refuses a bad currency, zero, negative or 3-decimal deposits', () => {
    expect(openAccountBody('US', '')).toMatchObject({ ok: false });
    for (const bad of ['0', '-5', '1.234', 'abc', '1,5']) expect(openAccountBody('USD', bad)).toMatchObject({ ok: false });
  });

  it('posts to /api/v1/customers/{id}/accounts', async () => {
    const post = vi.fn(async () => ({ data: { accountNumber: 'ACC-2000' } }));
    await openAccount(post as never, 12, { currency: 'USD', initialDeposit: 20 });
    expect(post).toHaveBeenCalledWith('/api/v1/customers/12/accounts', { currency: 'USD', initialDeposit: 20 });
    expect(accountsPath(12)).toBe('/api/v1/customers/12/accounts');
  });
});

describe('formError', () => {
  const failure = (status: number, problem: Record<string, unknown> | null = null, message = 'server text') =>
    new ApiError(message, { status, correlationId: null, retryAfterSeconds: null }, problem);

  it('explains a duplicate email (409)', () => {
    expect(formError(failure(409))).toBe('A customer with this email already exists.');
  });

  it('lists field errors of a 400', () => {
    expect(formError(failure(400, { errors: { initialPassword: 'size must be between 8 and 72' } })))
      .toBe('initialPassword: size must be between 8 and 72');
  });

  it('uses the (already friendly) message for other failures', () => {
    expect(formError(failure(403, null, 'You are not allowed to see this.'))).toBe('You are not allowed to see this.');
    expect(formError(new Error('boom'))).toBe('Something went wrong. Please try again.');
  });
});

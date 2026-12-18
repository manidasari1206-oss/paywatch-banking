import { ApiError } from '../api/client';
import type { Account, CreateCustomerBody, Customer, OpenAccountBody } from '../types';

// Request bodies and error texts of the two admin forms. Field names are those of banking-service's
// CreateCustomerRequest (fullName, email, initialPassword) and CreateAccountRequest (currency, initialDeposit).

export const CUSTOMERS_PATH = '/api/v1/customers';
export const accountsPath = (customerId: number) => `/api/v1/customers/${customerId}/accounts`;

type Built<T> = { ok: true; body: T } | { ok: false; error: string };

export function customerBody(fullName: string, email: string, initialPassword: string): Built<CreateCustomerBody> {
  const name = fullName.trim();
  const mail = email.trim();
  if (!name) return { ok: false, error: 'Please enter the customer\'s name.' };
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail)) return { ok: false, error: 'Please enter a valid email address.' };
  if (initialPassword.length < 8 || initialPassword.length > 72) {
    return { ok: false, error: 'The initial password must have 8 to 72 characters.' };
  }
  return { ok: true, body: { fullName: name, email: mail, initialPassword } };
}

/** depositText is optional. Empty = no deposit: the account opens with balance 0. */
export function openAccountBody(currency: string, depositText: string): Built<OpenAccountBody> {
  const cur = currency.trim().toUpperCase();
  if (!/^[A-Z]{3}$/.test(cur)) return { ok: false, error: 'The currency must be a 3-letter code such as USD.' };
  const text = depositText.trim();
  if (!text) return { ok: true, body: { currency: cur } };
  if (!/^\d+(\.\d{1,2})?$/.test(text) || Number(text) <= 0) {
    return { ok: false, error: 'The initial deposit must be above zero with at most two decimals, or empty.' };
  }
  return { ok: true, body: { currency: cur, initialDeposit: Number(text) } };
}

type PostFn = <T>(path: string, body?: unknown) => Promise<{ data: T }>;

export async function createCustomer(post: PostFn, body: CreateCustomerBody): Promise<Customer> {
  return (await post<Customer>(CUSTOMERS_PATH, body)).data;
}

export async function openAccount(post: PostFn, customerId: number, body: OpenAccountBody): Promise<Account> {
  return (await post<Account>(accountsPath(customerId), body)).data;
}

/** Plain text for a failed admin form: 409 duplicate email, 400 field errors, otherwise the server's own words. */
export function formError(e: unknown): string {
  if (!(e instanceof ApiError)) return 'Something went wrong. Please try again.';
  const status = e.meta?.status;
  if (status === 409) return 'A customer with this email already exists.';
  if (status === 400) {
    const errors = e.problem?.errors;
    if (errors && typeof errors === 'object') return Object.entries(errors).map(([f, m]) => `${f}: ${String(m)}`).join('; ');
  }
  return e.message;
}

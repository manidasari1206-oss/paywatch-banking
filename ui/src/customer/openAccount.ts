import type { Account } from '../types';

type PostFn = <T>(path: string, body?: unknown) => Promise<{ data: T }>;

export const OPEN_ACCOUNT_HINT = 'A new account starts with a zero balance.';
export const OPEN_ACCOUNT_DONE = 'Your new account is ready. It starts with a zero balance.';
export const OPEN_ACCOUNT_FAILED = 'We could not open a new account right now. Please try again in a moment.';

/** A customer opens an account for themselves: only the currency is sent, never a deposit (that is for the admin). */
export async function openOwnAccount(post: PostFn, customerId: number, currency: string): Promise<Account> {
  return (await post<Account>(`/api/v1/customers/${customerId}/accounts`, { currency })).data;
}

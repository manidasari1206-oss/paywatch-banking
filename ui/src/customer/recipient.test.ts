import { describe, expect, it } from 'vitest';
import { hasBalance, recipientName } from './recipient';
import { OPEN_ACCOUNT_DONE, OPEN_ACCOUNT_HINT, openOwnAccount } from './openAccount';
import type { Account, AccountPublic } from '../types';
import { vi } from 'vitest';

const minimal: AccountPublic = { accountNumber: 'ACC-1002', holderName: 'Bob Demo', currency: 'USD' };
const full: Account = { accountNumber: 'ACC-1001', customerId: 1, currency: 'USD', status: 'ACTIVE', balance: 312, createdAt: '2026-12-01T00:00:00Z' };

describe('recipient lookup answers', () => {
  it('uses the holder name of the minimal view (someone else\'s account: no balance)', () => {
    expect(recipientName(minimal, 'Asha Rao')).toBe('Bob Demo');
    expect(hasBalance(minimal)).toBe(false);
  });

  it('handles the full account of the caller\'s own other account: the name is the caller\'s', () => {
    expect(recipientName(full, 'Asha Rao')).toBe('Asha Rao');
    expect(hasBalance(full)).toBe(true);
  });
});

describe('customer opens another account', () => {
  it('sends only the currency (a customer never sends a deposit)', async () => {
    const post = vi.fn(async () => ({ data: { ...full, accountNumber: 'ACC-2000', balance: 0 } }));
    const account = await openOwnAccount(post as never, 7, 'EUR');
    expect(post).toHaveBeenCalledWith('/api/v1/customers/7/accounts', { currency: 'EUR' });
    expect(Object.keys((post.mock.calls[0] as unknown as [string, object])[1])).toEqual(['currency']);
    expect(account.balance).toBe(0);
  });

  it('tells the customer in plain words that the balance starts at zero', () => {
    expect(OPEN_ACCOUNT_HINT).toMatch(/zero balance/);
    expect(OPEN_ACCOUNT_DONE).toMatch(/zero balance/);
  });
});

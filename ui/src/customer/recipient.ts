import type { AccountLookup } from '../types';

/**
 * GET /api/v1/accounts/{n} answers with the full account for the owner and a minimal view
 * ({accountNumber, holderName, currency}, no balance) for everybody else. Only the name matters when checking a recipient.
 * The full account has no name, so for your own other account the caller passes its own name.
 */
export function recipientName(view: AccountLookup, ownName: string): string {
  return 'holderName' in view && view.holderName ? view.holderName : ownName;
}

/** Does the lookup carry a balance? (only the owner's full account does) */
export function hasBalance(view: AccountLookup): boolean {
  return 'balance' in view;
}

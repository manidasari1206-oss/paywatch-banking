import type { Progress, TransferOutcome } from '../api/transfer';

// Everything a customer can read about a payment result lives here, in plain words.
// No technical terms (keys, ids of requests, HTTP codes, service names) may ever appear in these texts.

export interface Friendly {
  tone: 'success' | 'info' | 'warn' | 'error';
  title: string;
  text: string;
  /** true when the same payment can safely be tried again (money is never taken twice) */
  canTryAgain: boolean;
}

const BY_REASON: Record<string, string> = {
  INSUFFICIENT_FUNDS: 'You do not have enough balance in this account for this payment.',
  UNKNOWN_ACCOUNT: 'We could not find that account. Please check the account number.',
  SAME_ACCOUNT: 'You cannot send money to the same account.',
  INVALID_AMOUNT: 'Please enter an amount above zero with at most two decimal places.',
  ACCOUNT_NOT_ACTIVE: 'One of the accounts cannot be used for payments right now.',
  CURRENCY_MISMATCH: 'These two accounts use different currencies, so this payment is not possible.',
  ACCESS_DENIED: 'You are not allowed to send money from this account.',
};

export function paymentProgressText(p: Progress): string {
  return p.kind === 'sending' && p.attempt === 1
    ? 'Sending your payment…'
    : 'We are still processing your payment… Please do not close this page.';
}

/** The result of a payment that did NOT succeed, as a customer-friendly message. */
export function friendlyFailure(outcome: Exclude<TransferOutcome, { kind: 'success' }>): Friendly {
  switch (outcome.kind) {
    case 'unauthorized':
      return {
        tone: 'warn', title: 'Please sign in again', canTryAgain: false,
        text: 'Your session has expired. Please sign in again. No money was taken for this payment.',
      };
    case 'rate-limited':
      return {
        tone: 'warn', title: 'Please slow down', canTryAgain: false,
        text: `Too many requests, try again in ${outcome.retryAfterSeconds} seconds.`,
      };
    case 'gave-up':
      return {
        tone: 'error', title: 'We could not confirm your payment', canTryAgain: true,
        text: 'We could not reach the bank just now, so we do not know if this payment went through. '
          + 'It is safe to try again: your money will not be taken twice.',
      };
    case 'rejected': {
      if (outcome.status === 409) {
        return {
          tone: 'info', title: 'Your payment is still being processed', canTryAgain: true,
          text: 'Please wait a moment and check again. Your money will not be taken twice.',
        };
      }
      const reason = typeof outcome.problem?.reason === 'string' ? outcome.problem.reason : '';
      return {
        tone: 'error', title: 'Payment not completed', canTryAgain: false,
        text: BY_REASON[reason] ?? 'We could not complete this payment. Please check the details and try again.',
      };
    }
  }
}

export const REPLAY_TITLE = 'This payment was already processed';
export const REPLAY_TEXT = 'We found this payment from a moment ago, so nothing was taken again.';

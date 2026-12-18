import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { TransferOutcome } from '../api/transfer';
import { friendlyFailure, paymentProgressText, REPLAY_TEXT, REPLAY_TITLE } from './messages';
import { ConfirmStep, SuccessScreen } from './SendParts';

// Words a customer must never see on a customer screen.
const TECHNICAL = /idempot|correlation|\bkey\b|\bhttp\b|(?<![\d.,$])(?:40\d|41\d|42\d|50[234])(?![\d,.]\d)|gateway|jaeger|loki|grafana|kafka|problem|json|trace|service|X-[A-Z]|retry-after|uuid|banking-service|header|status code|exception|null|undefined/i;

const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ');

describe('customer screens never contain technical terms', () => {
  const reasons = ['INSUFFICIENT_FUNDS', 'UNKNOWN_ACCOUNT', 'SAME_ACCOUNT', 'INVALID_AMOUNT', 'ACCOUNT_NOT_ACTIVE', 'CURRENCY_MISMATCH', 'SOMETHING_NEW'];
  const failures: Array<Exclude<TransferOutcome, { kind: 'success' }>> = [
    ...reasons.map((reason) => ({ kind: 'rejected' as const, status: 422, problem: { reason, detail: 'Idempotency-Key reused HTTP 422' }, correlationId: 'abc' })),
    { kind: 'rejected', status: 404, problem: { title: 'Not Found', detail: 'Account X not found' }, correlationId: 'abc' },
    { kind: 'rejected', status: 409, problem: { reason: 'IDEMPOTENCY_IN_PROGRESS' }, correlationId: 'abc' },
    { kind: 'rejected', status: 400, problem: null, correlationId: null },
    { kind: 'rate-limited', retryAfterSeconds: 7, problem: { title: 'Too Many Requests' }, correlationId: 'abc' },
    { kind: 'gave-up', attempts: 3, reason: 'HTTP 503 Service Unavailable', problem: { title: 'Banking service unavailable' }, correlationId: 'abc' },
    { kind: 'unauthorized', correlationId: 'abc' },
    { kind: 'rejected', status: 403, problem: { reason: 'ACCESS_DENIED', detail: 'You are not allowed to do this.' }, correlationId: 'abc' },
  ];

  it('every failure message is plain language', () => {
    for (const f of failures) {
      const m = friendlyFailure(f);
      expect(`${m.title} ${m.text}`).not.toMatch(TECHNICAL);
    }
  });

  it('shows the specific friendly texts', () => {
    const by = (reason: string) => friendlyFailure({ kind: 'rejected', status: 422, problem: { reason }, correlationId: null }).text;
    expect(by('INSUFFICIENT_FUNDS')).toMatch(/enough balance/);
    expect(by('UNKNOWN_ACCOUNT')).toMatch(/could not find that account/);
    expect(friendlyFailure({ kind: 'rate-limited', retryAfterSeconds: 7, problem: null, correlationId: null }).text)
      .toBe('Too many requests, try again in 7 seconds.');
    expect(friendlyFailure({ kind: 'gave-up', attempts: 3, reason: 'x', problem: null, correlationId: null }).canTryAgain).toBe(true);
    const expired = friendlyFailure({ kind: 'unauthorized', correlationId: null });
    expect(expired.text).toMatch(/session has expired/);
    expect(expired.canTryAgain).toBe(false);   // sign in first, then send again
    expect(friendlyFailure({ kind: 'rejected', status: 403, problem: { reason: 'ACCESS_DENIED' }, correlationId: null }).text)
      .toMatch(/not allowed to send money from this account/);
    expect(friendlyFailure({ kind: 'rejected', status: 422, problem: { reason: 'INSUFFICIENT_FUNDS' }, correlationId: null }).canTryAgain).toBe(false);
  });

  it('progress text is friendly, including while retrying', () => {
    const key = 'KEY-123';
    expect(paymentProgressText({ kind: 'sending', attempt: 1, maxAttempts: 3, key })).toBe('Sending your payment…');
    const retrying = paymentProgressText({ kind: 'waiting', attempt: 1, maxAttempts: 3, key, seconds: 10, reason: 'HTTP 503' });
    expect(retrying).toMatch(/still processing your payment/);
    expect(retrying).not.toMatch(TECHNICAL);
    expect(retrying).not.toContain(key);
    expect(paymentProgressText({ kind: 'sending', attempt: 2, maxAttempts: 3, key })).toMatch(/still processing/);
  });

  it('the confirm step and the success screen contain no technical terms', () => {
    const confirm = text(renderToStaticMarkup(
      <ConfirmStep amount={25} currency="USD" fromAccount="ACC-1008" toAccount="ACC-1009" toLabel="Mum" holderName="Bob Demo" note="rent"
                   busy={false} onConfirm={() => {}} onBack={() => {}} />));
    expect(confirm).toContain('You are sending');
    expect(confirm).toContain('Sending to Bob Demo');
    expect(confirm).toContain('•••• 1009');
    expect(confirm).not.toContain('ACC-1009');   // account numbers are masked
    expect(confirm).not.toMatch(TECHNICAL);

    for (const replay of [false, true]) {
      const html = text(renderToStaticMarkup(
        <SuccessScreen amount={25} currency="USD" whenIso="2026-12-16T12:10:55Z" reference="PW00000295"
                       fromAccount="ACC-1008" toAccount="ACC-1009" holderName="Bob Demo" status="COMPLETED" balanceAfter={944.46}
                       replay={replay} onDone={() => {}} onPrint={() => {}} />));
      expect(html).not.toMatch(TECHNICAL);
      expect(html).toContain('PayWatch Bank');
      expect(html).toContain('Reference number');
      expect(html).toContain('Sent to Bob Demo');
      expect(html).toContain('PW00000295');
      expect(html).toContain('Successful');
      expect(html).toContain('Details for support');
      expect(html).toContain('Download / print receipt');
      expect(html).toContain('Done');
      expect(html).not.toContain('ACC-1008');
      expect(html.includes(REPLAY_TITLE)).toBe(replay);
      if (replay) expect(html).toContain(REPLAY_TEXT);
    }
  });

  it('the currency comes from the data: no hardcoded symbol', () => {
    const base = { amount: 10, whenIso: '2026-12-16T12:00:00Z', reference: 'PW1', fromAccount: 'A-1111', toAccount: 'B-2222', holderName: 'Bob Demo',
      status: 'COMPLETED', balanceAfter: null, replay: false, onDone: () => {}, onPrint: () => {} };
    const eur = text(renderToStaticMarkup(<SuccessScreen {...base} currency="EUR" />));
    const jpy = text(renderToStaticMarkup(<SuccessScreen {...base} currency="JPY" />));
    expect(eur).toMatch(/€|EUR/);
    expect(jpy).toMatch(/¥|JPY|￥/);
    expect(eur).not.toMatch(/\$/);
  });
});

import { DEMO_LABEL, DepositsView, LoansView, OffersView } from './PromoPages';

describe('promo pages', () => {
  it('are labelled as demo content and contain no technical terms', () => {
    for (const view of [<LoansView currency="USD" />, <DepositsView currency="EUR" />, <OffersView />]) {
      const html = text(renderToStaticMarkup(view));
      expect(html).toContain(DEMO_LABEL);
      expect(html).not.toMatch(TECHNICAL);
    }
  });

  it('use the currency they are given, with an EMI worked out', () => {
    const html = text(renderToStaticMarkup(<LoansView currency="EUR" />));
    expect(html).toMatch(/€/);
    expect(html).not.toMatch(/\$/);
    expect(html).toContain('Repayment breakdown');
  });
});

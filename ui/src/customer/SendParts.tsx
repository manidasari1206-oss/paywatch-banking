import { maskAccount, money } from '../components/format';
import { REPLAY_TEXT, REPLAY_TITLE } from './messages';

// Presentational pieces of the send-money flow: plain props in, markup out (easy to test).

export interface ConfirmProps {
  amount: number; currency: string; fromAccount: string; toAccount: string; toLabel?: string; holderName: string; note?: string;
  busy: boolean; onConfirm: () => void; onBack: () => void;
}

export function ConfirmStep(p: ConfirmProps) {
  return (
    <div className="card confirm" aria-labelledby="confirm-h" role="group">
      <h2 id="confirm-h">Please confirm</h2>
      <p className="confirm-recipient">Sending to <strong>{p.holderName}</strong></p>
      <p className="confirm-line">
        You are sending <strong>{money(p.amount, p.currency)}</strong> to{' '}
        <strong>{p.toLabel ? `${p.toLabel} (${maskAccount(p.toAccount)})` : maskAccount(p.toAccount)}</strong>
      </p>
      <p className="muted">From your account {maskAccount(p.fromAccount)}{p.note ? ` · Note: ${p.note}` : ''}</p>
      <div className="actions">
        <button type="button" onClick={p.onConfirm} disabled={p.busy}>{p.busy ? 'Sending…' : 'Confirm and send'}</button>
        <button type="button" className="secondary" onClick={p.onBack} disabled={p.busy}>Change details</button>
      </div>
    </div>
  );
}

export interface SuccessProps {
  amount: number; currency: string; whenIso: string; reference: string;
  fromAccount: string; toAccount: string; toLabel?: string; holderName: string;
  status: string; balanceAfter: number | null; replay: boolean;
  onDone: () => void; onPrint: () => void;
}

const STATUS_TEXT: Record<string, string> = { COMPLETED: 'Successful' };

export function SuccessScreen(p: SuccessProps) {
  return (
    <section className="receipt card" aria-labelledby="success-h">
      <svg className="check" viewBox="0 0 52 52" role="img" aria-label="Payment successful">
        <circle className="check-circle" cx="26" cy="26" r="24" fill="none" />
        <path className="check-mark" fill="none" d="M14 27l8 8 16-17" />
      </svg>
      <h2 id="success-h">{p.replay ? REPLAY_TITLE : 'Payment successful'}</h2>
      {p.replay && <p className="muted">{REPLAY_TEXT}</p>}
      <p className="receipt-amount">{money(p.amount, p.currency)}</p>
      <p className="receipt-to">Sent to <strong>{p.holderName}</strong></p>
      <p className="muted">{new Date(p.whenIso).toLocaleString()}</p>
      <dl className="receipt-details">
        <dt>Reference number</dt><dd>{p.reference}</dd>
        <dt>From</dt><dd>PayWatch Bank<br />{maskAccount(p.fromAccount)}</dd>
        <dt>To</dt><dd>PayWatch Bank<br />{p.holderName}{p.toLabel && p.toLabel !== p.holderName ? ` (${p.toLabel})` : ''} · {maskAccount(p.toAccount)}</dd>
        <dt>Status</dt><dd>{STATUS_TEXT[p.status] ?? p.status}</dd>
        {p.balanceAfter != null && <><dt>Balance after</dt><dd>{money(p.balanceAfter, p.currency)}</dd></>}
      </dl>
      <details className="support">
        <summary>Details for support</summary>
        <p>Reference: {p.reference}</p>
      </details>
      <div className="actions no-print">
        <button type="button" className="secondary" onClick={p.onPrint}>Download / print receipt</button>
        <button type="button" onClick={p.onDone}>Done</button>
      </div>
    </section>
  );
}

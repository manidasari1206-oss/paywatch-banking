import { useEffect, useRef, useState, type FormEvent } from 'react';
import { api, ApiError } from '../api/client';
import { newIdempotencyKey, submitTransfer, type Progress, type TransferOutcome } from '../api/transfer';
import { useApi } from '../api/useApi';
import { Friendly } from '../components/State';
import { maskAccount, money, reference } from '../components/format';
import { useAuth } from '../auth/AuthContext';
import type { Account, AccountLookup, TransferRequest, TransferResponse } from '../types';
import { recipientName } from './recipient';
import { friendlyFailure, paymentProgressText } from './messages';
import { usePayees } from './payees';
import { ConfirmStep, SuccessScreen } from './SendParts';

// One click of "Confirm and send" = one key. It is created here, never shown, and reused by every retry.
interface Click { key: string; request: TransferRequest; currency: string; toLabel?: string; holderName: string; savePayeeAs?: string }

type Step =
  | { name: 'form' }
  | { name: 'confirm'; request: TransferRequest; currency: string; toLabel?: string; holderName: string }
  | { name: 'sending' }
  | { name: 'failed'; outcome: Exclude<TransferOutcome, { kind: 'success' }> }
  | { name: 'done'; transfer: TransferResponse; replay: boolean; balanceAfter: number | null };

export function SendMoneyPage() {
  const { session } = useAuth();
  const customerId = session!.customerId!;
  const [accounts, reloadAccounts] = useApi<Account[]>(`/api/v1/customers/${customerId}/accounts`);
  const { payees, save: savePayee, remove: removePayee } = usePayees(customerId);

  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
  const [note, setNote] = useState('');
  const [saveAs, setSaveAs] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [checking, setChecking] = useState(false);
  const [step, setStep] = useState<Step>({ name: 'form' });
  const [progress, setProgress] = useState<Progress | null>(null);
  const [click, setClick] = useState<Click | null>(null);
  const [countdown, setCountdown] = useState(0);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearInterval(timer.current), []);

  function startCountdown(seconds: number) {
    window.clearInterval(timer.current);
    setCountdown(seconds);
    timer.current = window.setInterval(() => setCountdown((s) => {
      if (s <= 1) { window.clearInterval(timer.current); return 0; }
      return s - 1;
    }), 1000);
  }

  const own = accounts.status === 'ok' ? accounts.data : [];
  const fromAccount = own.find((a) => a.accountNumber === (from || own[0]?.accountNumber));

  async function review(e: FormEvent) {
    e.preventDefault();
    setFormError(null);
    if (!fromAccount) return;
    const value = Number(amount);
    const target = to.trim();
    if (!Number.isFinite(value) || value <= 0) { setFormError('Please enter an amount above zero.'); return; }
    if (target === fromAccount.accountNumber) { setFormError('You cannot send money to the same account.'); return; }
    setChecking(true);
    let holderName: string;
    try {
      // does the recipient exist? Someone else's account comes back without a balance, just the holder's name
      const found = await api.get<AccountLookup>(`/api/v1/accounts/${encodeURIComponent(target)}`);
      holderName = recipientName(found.data, session!.displayName);
    } catch (err) {
      setChecking(false);
      setFormError(err instanceof ApiError && err.meta?.status === 404
        ? 'We could not find that account. Please check the account number.'
        : 'We could not check the account number right now. Please try again.');
      return;
    }
    setChecking(false);
    const toLabel = payees.find((p) => p.account === target)?.name;
    setStep({
      name: 'confirm', currency: fromAccount.currency, toLabel, holderName,
      request: { fromAccount: fromAccount.accountNumber, toAccount: target, amount: value, ...(note.trim() ? { note: note.trim() } : {}) },
    });
  }

  async function send(c: Click) {
    setClick(c);
    setStep({ name: 'sending' });
    const result = await submitTransfer({
      request: c.request, key: c.key,
      onProgress: (p) => {
        setProgress(p);
        if (p.kind === 'waiting') startCountdown(p.seconds);
      },
    });
    setProgress(null);
    if (result.kind !== 'success') {
      if (result.kind === 'rate-limited') startCountdown(result.retryAfterSeconds);
      setStep({ name: 'failed', outcome: result });
      return;
    }
    if (c.savePayeeAs) savePayee({ name: c.savePayeeAs, account: c.request.toAccount });
    let balanceAfter: number | null = null;
    try {
      balanceAfter = (await api.get<Account>(`/api/v1/accounts/${encodeURIComponent(c.request.fromAccount)}`)).data.balance;
    } catch { /* the receipt is still correct without it */ }
    reloadAccounts();
    setStep({ name: 'done', transfer: result.transfer, replay: result.replay, balanceAfter });
  }

  function confirm(s: Extract<Step, { name: 'confirm' }>) {
    // ONE new key per click on "Confirm and send".
    void send({ key: newIdempotencyKey(), request: s.request, currency: s.currency, toLabel: s.toLabel, holderName: s.holderName,
      savePayeeAs: saveAs.trim() || undefined });
  }

  function reset() {
    setStep({ name: 'form' }); setTo(''); setAmount(''); setNote(''); setSaveAs(''); setClick(null); setFormError(null);
  }

  return (
    <section aria-labelledby="h-send">
      <h1 id="h-send" className="no-print">Send money</h1>
      <Friendly state={accounts} reload={reloadAccounts}>
        {(list) => list.length === 0 ? <p>You do not have an account to send money from yet.</p> : (
          <>
            {step.name === 'form' && (
              <form onSubmit={review} className="card form">
                <label>From
                  <select value={fromAccount?.accountNumber ?? ''} onChange={(e) => setFrom(e.target.value)}>
                    {list.map((a) => (
                      <option key={a.accountNumber} value={a.accountNumber}>
                        {maskAccount(a.accountNumber)} · {money(a.balance, a.currency)}
                      </option>
                    ))}
                  </select>
                </label>
                {payees.length > 0 && (
                  <fieldset className="payees">
                    <legend>Saved payees</legend>
                    {payees.map((p) => (
                      <span key={p.account} className="chip">
                        <button type="button" className="link" onClick={() => setTo(p.account)}>{p.name}</button>
                        <button type="button" className="chip-x" onClick={() => removePayee(p.account)}
                                aria-label={`Remove ${p.name} from saved payees`}>×</button>
                      </span>
                    ))}
                  </fieldset>
                )}
                <label>To account number
                  <input value={to} onChange={(e) => setTo(e.target.value)} required pattern="[A-Za-z0-9\-]{1,20}"
                         placeholder="Account number" autoComplete="off" />
                </label>
                <label>Amount{fromAccount ? ` (${fromAccount.currency})` : ''}
                  <input value={amount} onChange={(e) => setAmount(e.target.value)} required inputMode="decimal"
                         placeholder="0.00" autoComplete="off" />
                </label>
                <label>Note (optional)
                  <input value={note} onChange={(e) => setNote(e.target.value)} maxLength={200} />
                </label>
                {!payees.some((p) => p.account === to.trim()) && (
                  <label>Save this person as (optional)
                    <input value={saveAs} onChange={(e) => setSaveAs(e.target.value)} maxLength={40} placeholder="Name, e.g. Mum" />
                  </label>
                )}
                {formError && <p role="alert" className="err-text">{formError}</p>}
                <button type="submit" disabled={checking}>{checking ? 'Checking…' : 'Review payment'}</button>
              </form>
            )}

            {step.name === 'confirm' && (
              <ConfirmStep amount={step.request.amount} currency={step.currency} fromAccount={step.request.fromAccount}
                           toAccount={step.request.toAccount} toLabel={step.toLabel} holderName={step.holderName} note={step.request.note} busy={false}
                           onConfirm={() => confirm(step)} onBack={() => setStep({ name: 'form' })} />
            )}

            {step.name === 'sending' && (
              <div className="card" role="status" aria-live="polite">
                <p className="spinner-line"><span className="spinner" aria-hidden="true" />
                  {progress ? paymentProgressText(progress) : 'Sending your payment…'}</p>
                {progress?.kind === 'waiting' && <p className="muted">Trying again in {countdown} seconds.</p>}
              </div>
            )}

            {step.name === 'failed' && (() => {
              const f = friendlyFailure(step.outcome);
              const text = step.outcome.kind === 'rate-limited'
                ? (countdown > 0 ? `Too many requests, try again in ${countdown} seconds.` : 'You can try again now.')
                : f.text;
              return (
                <div role="alert" className={`notice ${f.tone}`}>
                  <h2>{f.title}</h2>
                  <p>{text}</p>
                  <div className="actions">
                    {f.canTryAgain && click && <button type="button" onClick={() => void send(click)}>Try again</button>}
                    <button type="button" className="secondary" onClick={() => setStep({ name: 'form' })}>
                      Back to the form
                    </button>
                  </div>
                </div>
              );
            })()}

            {step.name === 'done' && click && (
              <SuccessScreen amount={step.transfer.amount} currency={click.currency} whenIso={step.transfer.createdAt}
                             reference={reference(step.transfer.id)} fromAccount={step.transfer.fromAccount}
                             toAccount={step.transfer.toAccount} toLabel={click.toLabel} holderName={click.holderName} status={step.transfer.status}
                             balanceAfter={step.balanceAfter} replay={step.replay} onDone={reset}
                             onPrint={() => window.print()} />
            )}
          </>
        )}
      </Friendly>
    </section>
  );
}

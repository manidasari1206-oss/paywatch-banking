# Web UI (Step 8, 8b-A, 8b-B, 9B)

React + Vite + TypeScript in `ui/`. No UI framework, no router library, no state library: plain React, one CSS file.
The UI talks **only to the API gateway** (`http://localhost:8000`).
Since Step 8b-A it is a net-banking app: a **customer area** for customers and an **admin console** (Step 8b-B) for operations;
the admin area is the only place that shows correlation ids and Jaeger/Loki links.

## Run it

**Dev (hot reload, port 5173).** Needs the gateway (and the services behind it):

```
cd ui
npm install        # first time only
npm run dev        # http://localhost:5173
npm test           # Vitest unit tests
npm run build      # type check + production build into ui/dist
```

**Container (nginx, port 3001).** Part of the compose profile `app`:

```
cd infra
docker compose --profile app up -d --build ui      # only the UI
docker compose --profile app up -d --build         # everything
```
Open http://localhost:3001. Health: `docker ps` shows `healthy` (nginx answers `/healthz`).
The gateway allows CORS only for `http://localhost:5173` and `http://localhost:3001`: use `localhost`, not `127.0.0.1`.

### Configuration (build time)

| Variable | Default | Used for |
|---|---|---|
| `VITE_API_BASE_URL` | `http://localhost:8000` | the gateway |
| `VITE_JAEGER_URL` | `http://localhost:16686` | admin links |
| `VITE_GRAFANA_URL` | `http://localhost:3000` | admin links |
| `VITE_KAFKA_UI_URL` | `http://localhost:8080` | System page |
| `VITE_PROMETHEUS_URL` | `http://localhost:9090` | System page (alerts link) |

Vite bakes these into the JavaScript when it builds (dev: restart `npm run dev`; container: rebuild the image, e.g.
`docker build --build-arg VITE_API_BASE_URL=... -t paywatch/ui:local ui`). They are addresses the **browser** uses, so
they are `localhost` addresses, never container names. Copy `ui/.env.example` to `ui/.env.local` to override in dev.

## Sign-in and the token (Step 9B)

The first screen is a **username + password form** (`SignInPage.tsx`). It calls `POST /api/v1/auth/login` through the same
`api` wrapper, without a token. Admin: username `admin`; customers: their email; the demo passwords are in `infra/.env`
(never in the UI or in the tests). A wrong username and a wrong password both show **"Wrong username or password"**; too many
attempts (gateway login limit) and other trouble have their own friendly text; the button is disabled while it waits.

* **Session** (`src/auth/session.ts`, sessionStorage, gone when the tab closes): `role`, `customerId`, `displayName`, the JWT
  `token` and `expiresAt` (login time + `expiresInSeconds`). A session without a token, or past `expiresAt`, counts as **signed out**
  (`loadSession`).
* **Every call** carries `Authorization: Bearer <token>` (`authHeaders()`, used by `api/client.ts`, `api/transfer.ts` and the System
  page checks). Sign out only clears the browser copy; the token itself stays valid until it expires (no server-side logout, see
  [security.md](security.md)).
* **401** on any call except login: `endSession()` clears the session, leaves the note, the app shows the sign-in page with
  **"Your session has expired. Please sign in again."** An expiry timer in `AuthContext` does the same when the 30 minutes run out.
  In `api/transfer.ts` a 401 is a final answer (`kind: 'unauthorized'`): never retried, never "gave up"; the Idempotency-Key is not
  used up, nothing reached the ledger, the customer signs in and sends again.
* **403**: "You are not allowed to see this." (and, for a payment from someone else's account, "You are not allowed to send money from
  this account."). 502/503/504 keep their friendly texts and the retry with the same key.
* **Role routing** is unchanged (`src/auth/routes.ts`): the role in the session decides the area; the server enforces the rules
  (`docs/security.md`), the UI only hides what a role cannot use.

The recipient check in **Send money** (`GET /api/v1/accounts/{n}`) returns the full account for the customer's own accounts and only
`{accountNumber, holderName, currency}` (no balance) for anybody else's. `customer/recipient.ts` handles both; the confirm screen
says **"Sending to <holder name>"** and the receipt "Sent to <holder name>".

New buttons: customer dashboard **Open another account** (`POST /api/v1/customers/{id}/accounts` with only the currency; a new
account starts with a zero balance); admin Accounts page **Add customer** (`POST /api/v1/customers` with `fullName`, `email`,
`initialPassword`; 409 = duplicate email) and **Open account** per customer (`{currency, initialDeposit?}`; the deposit is
admin only and goes through the normal cash-deposit ledger entry). Customers can have many accounts; the list shows one row each.
No customer page calls an admin-only endpoint (customers list, transfers list, reconciliation, deposits, trial balance).

## Customer area

| Page | What it shows | Endpoints |
|---|---|---|
| Dashboard | greeting, total balance per currency, account cards (masked numbers), quick tiles (Send money, Statements, Loans, Deposits), recent activity, notification bell (the customer's SENT alerts, unread count) | `GET /customers/{id}`, `/customers/{id}/accounts`, `/accounts/{n}/statement`, `/notifications?account=&status=SENT` |
| Send money | from (own accounts), to account, amount, note, saved payees (localStorage, per customer), **confirm step**, then the success screen | `GET /accounts/{n}` (does the recipient exist?), `POST /transfers`, `GET /accounts/{n}` (balance after) |
| Statements | account picker, search, type and date filters, running balance, spending-insights chart (money in/out per day) | `GET /accounts/{n}`, `/accounts/{n}/statement?size=100` |
| Loans, Deposits, Offers | demo calculators and a carousel (see "Customer promo pages"); no backend | only the currency lookup |

* **Currency is never hardcoded.** Amounts are formatted with the `currency` of the account the API returned
  (`Intl.NumberFormat`); the total balance is shown per currency, never summed across currencies.
* **Account numbers are masked** (`•••• 1008`), also inside statement descriptions.
* **Running balance:** the API sends no running balance. The UI computes it from the current balance, walking back from
  the newest line; it only fetches page 0 (the latest 100 lines) because that is where the newest line is.
* **Success screen** (PhonePe-style): animated green check, amount, date/time, reference number (`PW` + transfer id),
  From and To ("PayWatch Bank" + masked account), status, balance after, **Download / print receipt** (browser print
  dialog; "Save as PDF" there; the print style shows only the receipt) and **Done**.
* **What a customer never sees:** idempotency keys, correlation ids, HTTP codes, service names, Jaeger/Loki/Grafana
  links. "Details for support" (collapsed) shows only the reference number. All wording is in
  `src/customer/messages.ts`; `customerText.test.tsx` fails if a technical word creeps into a customer message or into
  the confirm/success screens.
* Friendly messages: not enough balance, account not found, same account, invalid amount, "Too many requests, try
  again in N seconds", "This payment was already processed" (replay), "We are still processing your payment…" while
  retrying, "We could not confirm your payment … safe to try again" after 3 failed attempts.

## Admin area (Step 8b-B): the console

Table-based; technical details (correlation ids, Jaeger and Loki links) are allowed here and only here.

| Page | What it shows | Endpoints |
|---|---|---|
| Overview | KPI cards: last reconciliation run (status, time), matched count, open discrepancies by type, transfers today by status (counted from the latest 100 transfers, flagged when that may not cover the whole day); run-history chart | `GET /reconciliation/runs?limit=30`, `/reconciliation/discrepancies?status=OPEN`, `GET /transfers?size=100` |
| Reconciliation | **Run now** (spinner with elapsed seconds, then the result), runs table, discrepancies table (OPEN/RESOLVED and type filters) with a **detail drawer** (type, subject, expected vs actual, first seen, last seen, resolved at) | `POST /reconciliation/run`, `GET /reconciliation/runs`, `/discrepancies` |
| Transfers | all transfers newest first, paged, filter by account (sender or receiver), status and date; correlation id with **Jaeger** (search by `correlationId`) and **Grafana Explore on Loki** (`{service=~".+"} \|= "<id>"`) links | `GET /transfers?account=&status=&page=` |
| Notifications | per account: SENT and SUPPRESSED counts and the latest alerts; "Load counts for all accounts" (one account at a time, to stay under the gateway rate limit) | `GET /notifications?account=&status=` |
| Accounts | customers (paged) with their accounts and balances; **Ledger check** column | `GET /customers`, `/customers/{id}/accounts`, `/reconciliation/discrepancies?status=OPEN` |
| System | links to Grafana, Jaeger, Kafka UI, Prometheus alerts, gateway health JSON; "Check now" tests the four services through the gateway | the four read endpoints above |

Notes and limits:

* **Date filter on Transfers:** the API has no date parameter. Without a date the server filters and pages. With a date the UI loads
  up to 5 pages of 100 newest transfers (filtered by account and status on the server) and filters/pages them in the browser;
  it says so when it stopped searching.
* **Ledger check:** banking's `/reconciliation/ledger-summary` is internal and not exposed by the gateway. The column is therefore read from
  reconciliation's findings: `DRIFT` when an OPEN `BALANCE_DRIFT` exists for the account (its balance column differs from the sum
  of its ledger lines), otherwise `OK`. It is only as fresh as the last reconciliation run (every 60 s or **Run now**).
* **Notification counts** come from the lists (limit 200 per status); a count of 200 means "at least 200".
* **Gateway health JSON** has no CORS headers, so the UI cannot read it from the browser; it is a link. "Check now" uses real API calls
  through the gateway instead (any HTTP answer except 502/503/504 = reachable).

## Customer promo pages (Step 8b-B)

**Loans** (home, personal and car cards with sample rates, an EMI calculator with sliders, a donut of principal vs interest, a
year-by-year stacked chart and table), **Deposits** (fixed deposit calculator: amount, rate, tenure, compounding; maturity amount and a
growth chart) and **Offers** (a keyboard-operable carousel: ‹ ›, dots, arrow keys; pauses on hover/focus; no auto-advance with
reduced motion). All of it is client-side and labelled **"Demo content - no loan or deposit backend"**. The maths is in
`customer/finance.ts` (EMI = P·r·(1+r)^n / ((1+r)^n − 1); FD = P·(1 + r/m)^(m·t) or simple interest). The currency shown is the one the
API returns for the customer's first account.

## Polish

Skeleton loaders (`components/Ui.tsx` `Skeleton`) instead of bare "Loading…", empty states (`EmptyState`), error boxes with a Try again button
on every data block, a drawer that closes with Esc and returns focus, labelled inputs and table captions, a keyboard-operable carousel,
`prefers-reduced-motion` respected, a print stylesheet (printing the receipt hides the app chrome), and a page title per page
(`App.tsx`: "<Page> – PayWatch").

## Code walkthrough

`docs/ui-flow-walkthrough.md` follows every button from the React handler through the gateway route, controller, service and repository to the log events.

## The retry design (`src/api/transfer.ts`)

```
click "Confirm and send"  →  new Idempotency-Key (UUID)  →  attempt 1 ──ok──► done
                                    │ 502/503/504, timeout, network error
                                    ▼ wait Retry-After (else 1 s, then 2 s; max 30 s)
                               attempt 2 (SAME key) ... attempt 3 (SAME key) ──► "could not confirm"
```

* **Why the key is created once per click.** The key is the server's definition of "this one transfer". If the first
  attempt reached banking and only the answer was lost, the retry must be recognised as the same transfer: banking
  returns the stored answer (`Idempotent-Replay: true`) and money moves once. A new key per attempt would be a new
  transfer and could pay twice. A new key per *click* means a deliberate second payment is a second transfer, while
  automatic retries of one click never are.
* **Retried:** 502, 503, 504, a client timeout (20 s) and network errors, at most 3 attempts in total, waiting as long as
  `Retry-After` says (the gateway sends 10 s on its 503 fallback).
* **Never retried:** any 4xx. 429 shows "try again in N seconds" with a live countdown.
* **After giving up** (or a 409 "still being processed"): the customer gets a **Try again** button which resends the
  *saved* request with the *saved* key.
* **Replay detection:** since Step 8b the gateway exposes `Idempotent-Replay` to browsers; if the header is not visible the
  UI falls back to comparing the correlation id inside the stored answer with this request's.

## Tests (`npm test`, Vitest, no browser)

* `api/transfer.test.ts` – retry logic: same key on every retry (503, network error, timeout), `Retry-After`, no retry on
  4xx, gives up after 3, 429, replay detection; 401 is final (never retried), 403 is a rejection.
* `customer/customerText.test.tsx` – customer screens and messages never contain technical terms; masked accounts; the
  currency comes from the data.
* `auth/routes.test.ts` – role routing and the session storage.
* `auth/session.test.ts` – `authHeaders` with/without a session, expired session = signed out, `endSession` (note + event).
* `auth/login.test.tsx` – login success/failure texts (same for any 401), the sign-in form (demo note, disabled button, no dropdown).
* `api/client.test.ts` – Bearer header and JSON body, 401 clears the session (login 401 does not), 403 text.
* `customer/recipient.test.ts` – full vs minimal recipient view, "Open another account" body (currency only).
* `admin/accountAdmin.test.ts` – create-customer and open-account request bodies, validation, 409/400 texts.
* `customer/finance.test.ts` – EMI, yearly repayment breakdown, fixed deposit maturity.
* `admin/adminLogic.test.ts` – transfer filters (account/status/date), today-by-status KPIs, discrepancy counts, ledger check, notification counts.
* `customer/statement.test.ts` – running balance, filters, per-day totals. `links.test.ts` – Jaeger/Loki links.

The pages as a whole (layout, flows in a browser) are not covered by automated tests.

## Backend endpoints added for the UI (Step 8b-A, read-only)

banking-service: `GET /api/v1/customers` (paged), `GET /api/v1/customers/{id}/accounts`, `GET /api/v1/transfers`
(paged, newest first, optional `account` = from or to, optional `status`). They only read; no schema change and no
money-moving code touched. Gateway: no new route (the existing banking patterns already match them) but
`Idempotent-Replay` was added to the CORS exposed headers. See `docs/api-gateway.md`.

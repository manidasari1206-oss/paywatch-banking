# UI flow walkthrough: every button, from the click to the log line

This document follows each button and page action of the web UI through the whole system. It is read-only
documentation: nothing in the code was changed to write it.

**Line numbers** are exact for the code as it was when this file was written (end of Step 8b-B). If you edit a file the
numbers drift; the method and class names stay valid. Paths are relative to the repository root.

> **Authentication (Steps 9A + 9B):** every call below, except `POST /api/v1/auth/login`, carries `Authorization: Bearer <token>`
> (`ui/src/auth/session.ts` `authHeaders()`, spread into the fetch in `api/client.ts` and `api/transfer.ts`). The gateway checks it first
> (`api-gateway/…/security/JwtAuthGlobalFilter.java`, before the rate limiter), banking checks it again (`banking-service/…/security/JwtAuthFilter.java`)
> and then applies the ownership rules (`AccessPolicy`) inside the controllers. A 401 on any call ends the session and shows the sign-in page.
> The tables and chains below describe the business flow; the token check is an extra hop at the start of each row.
> See [security.md](security.md). **Line numbers:** rows and hops touched in Step 9B (sign-in, Open account buttons, the shared api hops, the
> Send money handlers, the gateway route lines) were refreshed; other numbers in the files that changed (`SendMoneyPage.tsx`,
> `DashboardPage.tsx`, `AccountsAdminPage.tsx`, the banking controllers) may be a few lines off, the method names are right.

## 1. The chain every API call follows

```
React component (handler)
  → ui/src/api/*  (api.get / api.post / submitTransfer)      the HTTP call, from the browser
  → api-gateway :8000  (route + rate limiter + circuit breaker)
  → service :8081 banking | :8082 notification | :8083 reconciliation
  → controller method → service method → repository (SQL)
  → log events (logs/<service>.log → Alloy → Loki)
```

### 1.1 Shared hops (the same for all calls)

| Hop | Where | What it does |
|---|---|---|
| `api.get` / `api.post` | `ui/src/api/client.ts:55-57` | thin wrappers around `call()` |
| `call()` | `ui/src/api/client.ts:39-47` | `fetch(config.apiBaseUrl + path)` (`:42`); reads `X-Correlation-Id` and `Retry-After`; turns a non-2xx answer into an `ApiError` |
| `useApi(path)` | `ui/src/api/useApi.ts:11-22` | runs `api.get` when the component mounts or `path` changes; state idle / loading / error / ok; `reload()` runs it again |
| `useApiMany(paths)` | `ui/src/api/useApi.ts:40-49` | `Promise.all` of several `api.get` (e.g. one per account) |
| `submitTransfer` | `ui/src/api/transfer.ts:43`, fetch at `:64` | the only POST that moves money: key, retry, timeout |
| Base URL | `ui/src/config.ts` (`VITE_API_BASE_URL`, default `http://localhost:8000`) | the UI talks only to the gateway |
| Gateway: correlation id | `api-gateway/.../filter/CorrelationIdWebFilter.java:51-68` | keeps a safe client id or creates a UUID, puts it on the request and the response (`X-Correlation-Id`) |
| Gateway: request log | same file `:78-85` | `event=GATEWAY_REQUEST route=<id> method= path= status= durationMs=` (INFO, DEBUG for `/actuator`) |
| Gateway: CORS | `api-gateway/src/main/resources/application.yml:31-40` | origins `localhost:5173` and `:3001`; exposed headers include `Idempotent-Replay`, `Retry-After`, `X-Correlation-Id` |
| Service: request log | banking `web/CorrelationIdFilter.java:49`, notification `web/CorrelationIdFilter.java:45`, reconciliation `web/CorrelationIdFilter.java:45` | `event=HTTP_REQUEST method= path= status= durationMs=` (every request, with the correlation id in the log pattern) |

### 1.2 The four gateway routes (`api-gateway/src/main/resources/application.yml`)

| Route id | Lines | Matches | Target | Filters |
|---|---|---|---|---|
| `banking-transfer-create` | `58-73` | `POST,OPTIONS /api/v1/transfers` | banking `:8081` | RequestRateLimiter (transfers bucket: 2/s, burst 5, `:118-119`), CircuitBreaker `banking` → `forward:/fallback/banking` |
| `banking` | `78-90` | `/api/v1/customers/**`, `/accounts/**`, `/transfers/**`, `/ledger/**` | banking `:8081` | RequestRateLimiter (reads bucket: 20/s, burst 40, `:121-122`), CircuitBreaker |
| `notification` | `92-100` | `/api/v1/notifications/**` | notification `:8082` (container: `lb://notification-service`) | RequestRateLimiter (reads) |
| `reconciliation` | `104-112` | exactly `/api/v1/reconciliation/run`, `/runs`, `/discrepancies` | reconciliation `:8083` | RequestRateLimiter (reads) |

Banking's internal `/api/v1/reconciliation/transfers` and `/ledger-summary` match no route, so the gateway answers 404.
The reconciliation-service reaches them directly (service to service, not through the gateway).

Gateway log events on the way: `GATEWAY_REQUEST` (every request), `GATEWAY_FALLBACK` (`web/FallbackController.java:32`, when
banking does not answer), `RATE_LIMIT_REDIS_UNAVAILABLE` (when Redis is down; requests are let through).

## 2. Every button and page action

Legend: **API** = HTTP method and URL (relative to the gateway). *No API* = the action is purely in the browser.
Customer-area actions come first, then the admin area. "Svc" = the service class, "Repo" = the repository.

### 2.1 Everywhere (header, sign-in)

| Button / action | Component and handler | API | Gateway route | Target controller.method | Svc → Repo | Main log events |
|---|---|---|---|---|---|---|
| **Sign-in page opens** | `SignInPage.tsx:42-69` `SignInPage` (form: `SignInForm`, `:15-37`) | *No API* (the old customer dropdown call was removed in Step 9B) | – | – | – | none |
| **Sign in** button (username + password) | `SignInPage.tsx:48` `submit` → `auth/login.ts:36` `login` → `api/client.ts:70` `api.post` → on success `AuthContext.tsx:14` `signIn` → `session.ts:42` `saveSession` (token, role, customerId, displayName, expiresAt in sessionStorage), then `#/<role home>` | `POST /api/v1/auth/login` `{username,password}`, NO token. 401 → "Wrong username or password" (never says which) | `banking-auth` (`yml:43-55`, login bucket 5/s burst 10, `JwtAuthGlobalFilter.java:62` lets `POST /api/v1/auth/login` through) | banking `AuthController.login` (`web/AuthController.java:23-26`) | `AuthService.login` (`service/AuthService.java:43`) → `AppUserRepository.findByUsername`, BCrypt check, `JwtService.issue` (`security/JwtService.java:65`) | `LOGIN_SUCCESS userId= role=` (`AuthService.java:56`) or `LOGIN_FAILED username=` (`:49`, WARN, same answer for unknown user and wrong password) |
| **Sign out** | `App.tsx:88` → `AuthContext.tsx:15` `signOut` → `session.ts:46` `clearSession` | *No API* (there is no server-side logout: the token stays valid until it expires, see security.md) | – | – | – | none |
| **Session ends by itself** (token expired / any call answered 401) | `api/client.ts:59` or `api/transfer.ts:91` → `session.ts:60` `endSession` (clears the session, leaves the note) → `AuthContext.tsx` listener and expiry timer → sign-in page shows "Your session has expired. Please sign in again." | *No API* (reaction to a 401 from the gateway `JwtAuthGlobalFilter.java:62` or banking `JwtAuthFilter.java:63`) | – | – | – | `GATEWAY_AUTH_REJECTED` (gateway `:108`) / `ACCESS_DENIED userId=- reason=` (banking `JwtAuthFilter.java:85`) |
| **Light/dark toggle** | `App.tsx:60` → `theme.ts` `applyTheme` | *No API* (localStorage) | – | – | – | none |
| **Navigation links** | `App.tsx` nav; hash change → `resolveRoute` (`auth/routes.ts:14`) | *No API* (role decides which pages open) | – | – | – | none |

### 2.2 Customer area

| Button / action | Component and handler | API | Gateway route | Target controller.method | Svc → Repo | Main log events |
|---|---|---|---|---|---|---|
| **Dashboard loads**: name | `DashboardPage.tsx:63` `useApi` | `GET /api/v1/customers/{id}` | `banking` | `CustomerController.get` (`:48-51`) | `CustomerService.get` (`:50-54`) → `CustomerRepository.findById` | `GATEWAY_REQUEST`, `HTTP_REQUEST` |
| Dashboard: accounts and balances | `DashboardPage.tsx:64` | `GET /api/v1/customers/{id}/accounts` | `banking` | `CustomerController.accountsOf` (`:43-46`) | `AccountService.forCustomer` (`service/AccountService.java:50-56`) → `AccountRepository.findByCustomerIdOrderById` (`repository/AccountRepository.java:17`) | same |
| Dashboard: recent activity | `DashboardPage.tsx:26` `useApiMany` (one call per account) | `GET /api/v1/accounts/{n}/statement?page=0&size=5` | `banking` | `AccountController.statement` (`web/AccountController.java:41-47`) | `AccountService.statement` (`:58-63`) → `JournalLineRepository.findStatement` (`repository/JournalLineRepository.java:15-23`) | same |
| **Quick tiles** (Send money, Statements, Loans, Deposits, Offers) | `DashboardPage.tsx` `TILES` → plain `href="#/customer/…"` | *No API* | – | – | – | none |
| **Notification bell** (open/close) | `NotificationBell.tsx:33` `onClick` (`:22` effect reloads when opened) | `GET /api/v1/customers/{id}/accounts` (`:10`), then `GET /api/v1/notifications?account={n}&status=SENT&limit=10` (`:14`, one per account) | `banking`, then `notification` (`yml:92-100`) | `CustomerController.accountsOf`; notification `NotificationController.list` (`web/NotificationController.java:26-32`) | `NotificationQueryService.forAccount` (`:23-24`) → `NotificationRepository.findByAccount` (`repository/NotificationRepository.java:43-60`) | `HTTP_REQUEST` in notification-service |
| **Open another account** (dashboard, customer) | `DashboardPage.tsx:110` `OpenAnotherAccount`, handler `open` (`:114`) → `customer/openAccount.ts` `openOwnAccount` → `api.post`. Body is only `{currency}`: no deposit field. Then the accounts reload. Text: "A new account starts with a zero balance." | `POST /api/v1/customers/{customerId}/accounts` `{currency}` | `banking` (`yml:78-90`) | `CustomerController.openAccount` (`web/CustomerController.java:73-95`; `access.requireCustomer(id)` at `:76`: a customer may only open for themself, `initialDeposit` from a customer = 403) | `AccountService.open` (`service/AccountService.java:34`) → `AccountRepository.nextAccountSequence`, `save` | `ACCOUNT_OPENED account= customerId= currency=` (`:40`) |
| **Send money: from-account list** | `SendMoneyPage.tsx:26` `useApi` | `GET /api/v1/customers/{id}/accounts` | `banking` | `CustomerController.accountsOf` | as above | as above |
| **Review payment** (submit) | form `SendMoneyPage.tsx` → `review` (`:56-83`); recipient check at `:68` | `GET /api/v1/accounts/{toAccount}` (404 → "could not find that account"). Since Step 9B the answer is the full account for your own accounts, or only `{accountNumber, holderName, currency}` (no balance) for someone else's: `customer/recipient.ts` `recipientName` takes the holder name for "Sending to <name>" | `banking` | `AccountController.get` (`:29-32`) | `AccountService.get` (`:44-47`) → `AccountRepository.findByAccountNumber` (`:14`) | `HTTP_REQUEST` (status 200/404) |
| Saved-payee chip / × | `SendMoneyPage.tsx:138` (fills "To"), `:139` (`removePayee`) | *No API* (localStorage, `customer/payees.ts`) | – | – | – | none |
| **Confirm and send** | `SendParts.tsx:21` `onConfirm` → `SendMoneyPage.tsx:110` `confirm` (creates the key) → `:85` `send` → `api/transfer.ts:46` `submitTransfer`, POST at `:68` | `POST /api/v1/transfers` + header `Idempotency-Key`, body `{fromAccount,toAccount,amount,note}` | `banking-transfer-create` (`yml:58-73`) | `TransferController.create` (`web/TransferController.java:65-87`) | `IdempotentTransferHandler.submit` → `TransferService.transfer` → `TransferProcessor.process` → `LedgerService.postEntry`, `AccountRepository`, `TransferRepository.save`, `OutboxWriter.transferCompleted` (see 3.1) | see 3.1 |
| After success: balance after | `SendMoneyPage.tsx:104` | `GET /api/v1/accounts/{from}` | `banking` | `AccountController.get` | `AccountService.get` | `HTTP_REQUEST` |
| **Change details** | `SendParts.tsx:22` `onBack` → `setStep('form')` | *No API* | – | – | – | none |
| **Try again** (after "could not confirm" / "still processing") | `SendMoneyPage.tsx:194` → `send(click)` with the SAME saved key | `POST /api/v1/transfers` (same key, same body) | `banking-transfer-create` | `TransferController.create` | replay path: `IdempotencyStore.claim` / `answerFromRedis` (3.1) | `IDEMPOTENT_REPLAY` |
| **Back to the form** (after an error) | `SendMoneyPage.tsx:195` | *No API* | – | – | – | none |
| **Download / print receipt** | `SendParts.tsx:60` `onPrint` → `SendMoneyPage.tsx` `window.print()`; print CSS in `styles.css` (`@media print`) | *No API* | – | – | – | none |
| **Done** | `SendParts.tsx` `onDone` → `SendMoneyPage.tsx:116` `reset` | *No API* | – | – | – | none |
| **Statements: account picker** | `StatementsPage.tsx:85` `onChange` (account list loaded at `:72`) | `GET /api/v1/customers/{id}/accounts`, then (3.3) | `banking` | `CustomerController.accountsOf` | as above | as above |
| Statements: lines | `StatementsPage.tsx:12-13` `useApi` | `GET /api/v1/accounts/{n}/statement?page=0&size=100` | `banking` | `AccountController.statement` | see 3.3 | see 3.3 |
| Statements: search / type / from / to | `StatementsPage.tsx:34-43` `set(...)` → `statement.ts` `applyFilters` | *No API* (filters the 100 loaded lines) | – | – | – | none |
| **Loans** sliders, "Try in the calculator" | `PromoPages.tsx:26` (sliders), `:66-67` (card button) → `finance.ts` | *No API* (demo content); currency: `GET /api/v1/customers/{id}/accounts` at `PromoPages.tsx:34` | `banking` | `CustomerController.accountsOf` | as above | `HTTP_REQUEST` |
| **Deposits** sliders, compounding select | `PromoPages.tsx:140-144` → `finance.ts` `fdMaturity` | *No API* (same currency lookup) | – | – | – | – |
| **Offers**: ‹ › dots, arrow keys | `PromoPages.tsx:196` (keys), `:203/205/208` (buttons) | *No API* | – | – | – | none |

### 2.3 Admin area

| Button / action | Component and handler | API | Gateway route | Target controller.method | Svc → Repo | Main log events |
|---|---|---|---|---|---|---|
| **Overview loads** | `OverviewPage.tsx:11-13` | `GET /api/v1/reconciliation/runs?limit=30`; `GET /api/v1/reconciliation/discrepancies?status=OPEN&limit=500`; `GET /api/v1/transfers?page=0&size=100` | `reconciliation` (`yml:104-112`) ×2, `banking` | recon `ReconciliationController.runs` (`:43-46`), `.discrepancies` (`:48-52`); banking `TransferController.list` (`web/TransferController.java:90-97`) | `ReconRunRepository.findRecent` (`:75-77`); `DiscrepancyRepository.find` (`:69-74`); `TransferQueryService.list` (`service/TransferQueryService.java:26-34`) → `TransferRepository.findAll/findByStatus/findByAccount…` (`repository/TransferRepository.java:25-31`) | `HTTP_REQUEST` in each service |
| Overview **Refresh** | `OverviewPage.tsx:20` → the three `reload` functions | the three GETs again | same | same | same | same |
| **Reconciliation: Run now** | `ReconciliationPage.tsx:41` → `run` (`:21-37`), POST at `:27` | `POST /api/v1/reconciliation/run` | `reconciliation` (`yml:104-112`) | `ReconciliationController.run` (`reconciliation-service/.../web/ReconciliationController.java:37-40`) | see 3.2 | `RECON_RUN_STARTED`, `RECON_MATCHED`, `RECON_DISCREPANCY_FOUND/RESOLVED`, `RECON_RUN_COMPLETED` / `RECON_RUN_FAILED` |
| Reconciliation: runs table | `ReconciliationPage.tsx:86` | `GET /api/v1/reconciliation/runs?limit=20` | `reconciliation` | `ReconciliationController.runs` | `ReconRunRepository.findRecent` | `HTTP_REQUEST` |
| Reconciliation: discrepancies | `ReconciliationPage.tsx:87-88` | `GET /api/v1/reconciliation/discrepancies?limit=200[&status=…]` | `reconciliation` | `ReconciliationController.discrepancies` | `DiscrepancyRepository.find` | `HTTP_REQUEST` |
| Status filter / Type filter / **Refresh** | `ReconciliationPage.tsx:115` (status → new GET), `:119` (type → `adminLogic.filterDiscrepancies`, browser only, `:126`), `:122` (reload) | status and refresh: the GET above; type: *No API* | `reconciliation` | same | same | same |
| **Details** (drawer) | `ReconciliationPage.tsx:137` `setSelected` → `DiscrepancyDrawer`, `components/Ui.tsx` `Drawer` (Esc/Close) | *No API* (uses the row already loaded) | – | – | – | none |
| **Transfers: filters** (account, status, from, to, Clear) | `TransfersPage.tsx:110-117` | no date: `GET /api/v1/transfers?page=&size=15[&status=][&account=]` (`:45`); with a date: up to 5 × `GET …?page=n&size=100` (`:72`), filtered in the browser by `adminLogic.filterTransfers` | `banking` | `TransferController.list` (`:90-97`) | `TransferQueryService.list` → `TransferRepository` | `HTTP_REQUEST` |
| Transfers: Previous / Next | `TransfersPage.tsx:33`, `:35` | no date: a new GET with `page=`; date mode: browser paging | `banking` | same | same | same |
| Transfers: Jaeger / Loki links | `components/Meta.tsx` `CorrelationLinks` → `links.ts` | *No API* (opens Jaeger / Grafana in a new tab) | – | – | – | none |
| **Notifications: Check account** | form `NotificationsMonitorPage.tsx:76` → `setSubmitted`; GETs at `:69-70` | `GET /api/v1/notifications?account=&status=SENT&limit=200` and `…status=SUPPRESSED…` | `notification` | `NotificationController.list` (`:26-32`) | `NotificationQueryService.forAccount` → `NotificationRepository.findByAccount` | `HTTP_REQUEST` (notification) |
| Notifications: **Load counts for all accounts** | `NotificationsMonitorPage.tsx:45` → `loadAll` (`:25`) → `countsFor` (`:12-15`), one account at a time with a 120 ms pause | `GET /api/v1/customers?size=100`, `GET /api/v1/customers/{id}/accounts` per customer, then 2 notification GETs per account | `banking`, `notification` | `CustomerController.list`, `accountsOf`, `NotificationController.list` | as above | `HTTP_REQUEST` |
| **Add customer** (Accounts page, admin) | `AccountsAdminPage.tsx:21` `submit` (form `AddCustomerForm`) → `admin/accountAdmin.ts` `customerBody` (checks) → `createCustomer` → `api.post`; then the list reloads and jumps to the last page (`created`, `:126`). 409 → "A customer with this email already exists." | `POST /api/v1/customers` `{fullName,email,initialPassword}` | `banking` (`yml:78-90`) | `CustomerController.create` (`web/CustomerController.java:41-46`; `access.requireAdmin()` at `:43`) | `CustomerService.create` (`service/CustomerService.java:39`) → `CustomerRepository.save` + `AppUserRepository.save` (BCrypt hash) in ONE transaction | `CUSTOMER_CREATED customerId=` (`:49`); duplicate email → 409 (no event); a customer token → `ACCESS_DENIED reason=admin_only` |
| **Open account** (row action, drawer, admin) | `AccountsAdminPage.tsx:153` button → `OpenAccountDrawer` (`:57-95`) `submit` (`:64`) → `accountAdmin.ts` `openAccountBody` (currency, optional `initialDeposit`) → `openAccount` → `api.post`; list reloads, all accounts of the customer still shown (one row each) | `POST /api/v1/customers/{id}/accounts` `{currency, initialDeposit?}` | `banking` (`yml:78-90`) | `CustomerController.openAccount` (`:73-95`; `requireAdmin()` for `initialDeposit` at `:79`) | `AccountService.open`; with a deposit also `DepositService.deposit` (`service/DepositService.java:49`: DR 1000 Cash, CR the account, balanced journal entry) | `ACCOUNT_OPENED`, and `DEPOSIT_REQUESTED` / `DEPOSIT_COMPLETED` when a deposit was given |
| **Accounts: loads** | `AccountsAdminPage.tsx:104-107` | `GET /api/v1/customers?page=&size=10`; `GET /api/v1/customers/{id}/accounts` per customer; `GET /api/v1/reconciliation/discrepancies?status=OPEN&limit=500` (ledger check) | `banking`, `reconciliation` | `CustomerController.list`, `accountsOf`; recon `.discrepancies` | as above | `HTTP_REQUEST` |
| Accounts: Refresh / Previous / Next / search | `AccountsAdminPage.tsx` Refresh (`refresh`, `:124`), Previous / Next (page state), search (browser only) | reload and paging: the GETs above; search: *No API* | same | same | same | same |
| **System: Check now** | `SystemPage.tsx:62` → `run` (`:40`) → `check` (`:16`), `fetch` at `:20` (now with the Bearer token) | four GETs through the gateway: `/api/v1/reconciliation/runs?limit=1`, `/api/v1/customers?size=1`, `/api/v1/notifications?account=ACC-0` and the first again | `reconciliation`, `banking`, `notification` | as above | as above | `HTTP_REQUEST` in each service |
| System: tool links | `SystemPage.tsx` `LINKS` (Grafana, Jaeger, Kafka UI, Prometheus alerts, gateway `/actuator/health`) | *No API* (opened in a new tab) | – | – | – | – |
| Any **Try again** on an error box | `components/State.tsx:14` / `:42` → `reload` | repeats the failed GET | as the original | as the original | as the original | as the original |

## 3. The three long chains, step by step

### 3.1 The "Confirm and send" button (Send money)

1. **Click** `Confirm and send` (`ui/src/customer/SendParts.tsx:21`) → `confirm` creates ONE key per click and calls `send`:

   ```tsx
   // ui/src/customer/SendMoneyPage.tsx
   106  function confirm(s: Extract<Step, { name: 'confirm' }>) {
   107    // ONE new key per click on "Confirm and send".
   108    void send({ key: newIdempotencyKey(), request: s.request, currency: s.currency, toLabel: s.toLabel,
   ```
2. **`submitTransfer`** (`ui/src/api/transfer.ts`) sends the POST, and repeats it with the same key on 502/503/504, timeout or network error (max 3 attempts):

   ```ts
   68  const res = await fetchFn(`${baseUrl}/api/v1/transfers`, {
   69    method: 'POST',
   70    // the SAME key on every attempt of this click
   71    headers: { 'Content-Type': 'application/json', Accept: 'application/json', 'Idempotency-Key': key, ...authHeaders() },
   72    body: JSON.stringify(request),
   73    signal: controller.signal,
   74  });
   ```
3. **Gateway**: `CorrelationIdWebFilter` (`:51-68`) sets `X-Correlation-Id`; route `banking-transfer-create` matches; the rate limiter allows 2 per second (burst 5) per IP, else 429; the circuit breaker answers 503 if banking is down:

   ```yaml
   # api-gateway/src/main/resources/application.yml
   58  - id: banking-transfer-create
   59    uri: ${gateway.targets.banking}
   61      - Path=/api/v1/transfers
   64      - Method=POST,OPTIONS
   66    - name: RequestRateLimiter
   68        rate-limiter: "#{@transfersRateLimiter}"
   70    - name: CircuitBreaker
   73        fallbackUri: forward:/fallback/banking
   ```
   Log: `event=GATEWAY_REQUEST route=banking-transfer-create method=POST path=/api/v1/transfers status=201 durationMs=…`.
4. **Banking controller** (`banking-service/.../web/TransferController.java`):

   ```java
   73  @RequestHeader(name = Idempotency.HEADER, required = false) String idempotencyKey,
   74  @Valid @RequestBody TransferRequest request) {
   75  Idempotency.requireValidKey(idempotencyKey);
   76  IdempotentResponse result = idempotentTransfers.submit(idempotencyKey, request);
   ...
   80  if (result.replay()) {
   81      response.header(Idempotency.REPLAY_HEADER, "true");
   ```
5. **Idempotency** (`idempotency/IdempotentTransferHandler.java`): `submit` (`:58-74`) claims the key in Redis (`IdempotencyStore.claim`, `IdempotencyStore.java:46`). If the key already has a stored answer it is returned as a replay (`answerFromRedis`, `:77`, log `IDEMPOTENT_REPLAY source=redis`); otherwise `process` (`:99-123`) checks the database for the key and runs the transfer:

   ```java
   99  private IdempotentResponse process(String key, String hash, TransferRequest request) {
   101     Optional<Transfer> existing = transfers.findFirstByIdempotencyKeyAndStatusNot(key, TransferStatus.FAILED);
   102     if (existing.isPresent()) { return backstop(key, hash, existing.get(), "existing_row"); }
   ...
   108     result = completed(transferService.transfer(request, key, hash));
   ...
   121     remember(key, result);              // stores the answer in Redis for 24 h
   ```
   Logs: `IDEMPOTENCY_KEY_STORED`, or `IDEMPOTENT_REPLAY`, `IDEMPOTENCY_KEY_REUSED`, `IDEMPOTENCY_IN_PROGRESS`, `IDEMPOTENCY_DB_BACKSTOP`.
6. **Transfer service** (`service/TransferService.java:51-67`): logs `TRANSFER_REQUESTED`, calls the processor, logs `TRANSFER_COMPLETED` (or `TRANSFER_REJECTED` / `TRANSFER_FAILED`):

   ```java
   57  log.info("event=TRANSFER_REQUESTED from={} to={} amount={} idempotencyKey={}", ...);
   61  Transfer done = processor.process(from, to, amount, request.note(), idempotencyKey, requestHash);
   64  log.info("event=TRANSFER_COMPLETED transferId={} journalEntryId={} durationMs={}", ...);
   ```
7. **Processor** (`service/TransferProcessor.java:51-114`, ONE database transaction): validate (`VALIDATION_PASSED`, `:65`), lock both accounts in id order (`ACCOUNTS_LOCKED`, `:76`), check the balance (`BALANCE_CHECKED`, `:86`), post the double-entry journal (`LedgerService.postEntry`, `JOURNAL_POSTED`, `:94-98`), update balances (`BALANCES_UPDATED`, `:101-107`), save the transfer and write the outbox row in the same transaction:

   ```java
   109  Transfer saved = transfers.save(Transfer.completed(fromNumber, toNumber, amount, note, entry.getId())
   110          .withIdempotency(idempotencyKey, requestHash));
   112  // 6. Outbox event, same transaction: committed together with the money movement or not at all
   113  outbox.transferCompleted(saved, from.getCurrency());   // OutboxWriter.java:37, log OUTBOX_EVENT_CREATED :59
   ```
   Repositories touched: `AccountRepository` (`findIdByAccountNumber`, `findByIdForUpdate`), `JournalEntryRepository` / `JournalLineRepository`, `TransferRepository.save`, `OutboxRepository`.
8. **Response**: banking answers 201 and the JSON; the gateway adds `X-Correlation-Id`; the UI shows the success screen, then reads the balance (`GET /api/v1/accounts/{from}`, `SendMoneyPage.tsx:100`).
9. **Asynchronously** (not part of the click): `OutboxPublisher.publishPending` (`outbox/OutboxPublisher.java:58`, log `OUTBOX_PUBLISHED`) sends `transfers.completed` to Kafka; notification-service consumes it (`consumer/TransferCompletedListener.java:28-29`; logs `EVENT_RECEIVED`, `NOTIFICATION_SAVED` or `NOTIFICATION_SUPPRESSED`, `OFFSET_COMMITTED`) and reconciliation-service stores it (`consumer/TransferCompletedListener.java:28-29`; logs `RECON_EVENT_STORED`, `OFFSET_COMMITTED`).
10. **If banking is down**: the circuit breaker's fallback `FallbackController.banking` (`api-gateway/.../web/FallbackController.java:26-40`, log `GATEWAY_FALLBACK`) answers 503 with `Retry-After: 10`; the UI waits and resends with the same key; if the first attempt had gone through, step 5 answers it as a replay.

### 3.2 The "Run now" button (Operations / Reconciliation)

1. **Click** `Run now` (`ui/src/admin/ReconciliationPage.tsx:41`) → `run` (`:21-37`):

   ```tsx
   26  try {
   27    const r = await api.post<ReconRun>('/api/v1/reconciliation/run');
   28    setResult({ run: r.data, meta: r.meta });
   29    onDone();                       // reloads the runs and discrepancies tables
   ```
2. **Gateway**: route `reconciliation` accepts exactly three paths, rate limit "reads" (20/s, burst 40):

   ```yaml
   104  - id: reconciliation
   105    uri: ${gateway.targets.reconciliation}
   107      - Path=/api/v1/reconciliation/run,/api/v1/reconciliation/runs,/api/v1/reconciliation/discrepancies
   109    - name: RequestRateLimiter
   ```
3. **Controller** (`reconciliation-service/.../web/ReconciliationController.java`):

   ```java
   37  @PostMapping("/run")
   38  public ReconRun run() {
   39      return reconciliation.run(RunTrigger.MANUAL);
   40  }
   ```
4. **`ReconciliationService.run`** (`service/ReconciliationService.java:57-113`):

   ```java
   60  runId = runs.start(trigger, clock.instant());              // INSERT ... 'RUNNING'; a second one at the same time is refused (409)
   72  Instant cutoff = clock.instant().minusSeconds(props.graceSeconds());
   76  List<BankingTransfer> transfers = banking.completedTransfersBefore(cutoff)...   // HTTP to banking
   78  LedgerSummary ledger = banking.ledgerSummary();                                  // HTTP to banking
   79  List<ReceivedEvent> received = events.findFromTransferId(props.minTransferId()); // reconciliation's own DB
   81  ReconciliationChecker.Result result = checker.check(transfers, received, ledger, banking::findTransfer);
   85  DiscrepancyWriter.Outcome outcome = writer.apply(runId, result, clock.instant());   // committed here
   ```
   Repositories: `ReconRunRepository.start` (`repository/ReconRunRepository.java:39-48`), `.complete` (`:50`) or `.fail` (`:58`), `ReceivedEventRepository.findFromTransferId` (`:44`), `DiscrepancyRepository.insert/touch/resolve` (via `DiscrepancyWriter.apply`, `service/DiscrepancyWriter.java:39`).
5. **Service-to-service HTTP** (directly, NOT through the gateway) — `reconciliation-service/.../banking/BankingClient.java`:

   ```java
   39  TransfersPage result = call(() -> http.get()
   40          .uri(u -> u.path("/api/v1/reconciliation/transfers")
   41                  .queryParam("to", cutoff.toString()) ...
   45          .header(CORRELATION_HEADER, correlationId())
   60  LedgerSummary s = call(() -> http.get().uri("/api/v1/reconciliation/ledger-summary")
   ```
   These land on banking's internal `ReconciliationController` (`reconciliation/ReconciliationController.java:31` `transfers`, `:41` `ledgerSummary`) → `ReconciliationReadService.completedTransfers` (`:27-45`, SQL on `transfers`) and `.ledgerSummary` (`:49`, one REPEATABLE_READ snapshot comparing each account's balance column with the sum of its journal lines). A mismatch is a `BALANCE_DRIFT`.
6. **Log events** (in order): `RECON_RUN_STARTED` (`:73`), `RECON_MATCHED` (`:82`), `RECON_DISCREPANCY_FOUND` (`:88`) / `RECON_DISCREPANCY_RESOLVED` (`:92`) per change, `RECON_RUN_COMPLETED` (`:95`); on an error `RECON_RUN_FAILED` (`:105`, the run is marked FAILED and nothing else changes).
7. **Back to the browser**: the finished run (`runs.findById`, `:113`) is returned; the UI shows "Run N COMPLETED: X transfers checked, Y matched, Z discrepancies" and reloads both tables.

### 3.3 The Statement page

1. **Open** Statements (customer): `StatementsPage.tsx:72` loads the accounts (`GET /api/v1/customers/{id}/accounts`, 2.2); the picker (`:85`) chooses one. The account's balance comes from that same answer.
2. **Statement fetch** (`StatementsPage.tsx:10-21`):

   ```tsx
   12  const [state, reload] = useApi<Page<StatementLine>>(
   13    `/api/v1/accounts/${encodeURIComponent(account.accountNumber)}/statement?page=0&size=100`);
   ...
   17  const all = useMemo(
   18    () => (state.status === 'ok' ? withRunningBalance(state.data.content, account.balance) : []),
   ```
   The running balance is computed in the browser (`customer/statement.ts` `withRunningBalance`): the newest line leaves the account at its current balance, older lines are derived by walking back.
3. **Gateway**: route `banking` (`yml:78-90`), reads rate limit, circuit breaker; log `GATEWAY_REQUEST route=banking method=GET path=/api/v1/accounts/ACC-1008/statement status=200`.
4. **Controller** (`banking-service/.../web/AccountController.java`):

   ```java
   41  @GetMapping("/statement")
   42  public PageResponse<StatementLineDto> statement(
   43          @PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber,
   44          @RequestParam(defaultValue = "0") int page,
   45          @RequestParam(defaultValue = "20") int size) {
   46      return accounts.statement(accountNumber, page, size);
   ```
5. **Service** (`service/AccountService.java:58-63`) finds the account, caps the page size at 100 and asks the repository:

   ```java
   58  @Transactional(readOnly = true)
   59  public PageResponse<StatementLineDto> statement(String accountNumber, int page, int size) {
   60      Account account = get(accountNumber);                       // 404 UNKNOWN_ACCOUNT if missing
   61      int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
   62      return PageResponse.from(lines.findStatement(account.getId(), PageRequest.of(Math.max(page, 0), safeSize)));
   ```
6. **Repository** (`repository/JournalLineRepository.java:15-23`), newest first:

   ```java
   15  @Query(value = """
   16          select new com.paywatch.banking.dto.StatementLineDto(
   17              l.id, e.id, e.entryType, l.direction, l.amount, e.description, e.createdAt)
   18          from JournalLine l join l.entry e
   19          where l.accountId = :accountId
   20          order by l.id desc
   21          """,
   ```
7. **Log**: `event=HTTP_REQUEST method=GET path=/api/v1/accounts/ACC-1008/statement status=200 durationMs=…` (banking, `web/CorrelationIdFilter.java:49`). There is no business log event for a read.
8. **In the browser**: filters (search, type, dates, `StatementsPage.tsx:34-43`) only filter the 100 loaded lines (`statement.ts` `applyFilters`); the chart is `totalsByDay` + `SpendingChart.tsx`; account numbers in descriptions are masked by `friendlyDescription`.

## 4. How to follow one request through the logs

1. Pick the correlation id (admin Transfers page shows it; or `X-Correlation-Id` in the browser's network tab).
2. Loki (Grafana Explore): `{service=~".+"} |= "<id>"` shows `GATEWAY_REQUEST`, banking's `HTTP_REQUEST`/`TRANSFER_*`, and later the notification and reconciliation consumer lines.
3. Jaeger: search service `api-gateway`, tag `correlationId=<id>`: one trace from the gateway span through banking, the outbox publish and the two consumers.

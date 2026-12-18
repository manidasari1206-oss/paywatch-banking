# Security (Step 9A): login, JWT and ownership checks

Scope: banking-service and api-gateway (Step 9A); the web UI logs in with a username and password since Step 9B (see "The web UI" below).

## The flow

```
POST /api/v1/auth/login {username, password}
   gateway: public route "banking-auth", own rate limit (5/s, burst 10 per IP)
   banking AuthService: BCrypt check against app_users  ->  JWT (HS256, 30 min)

every other call:  Authorization: Bearer <token>
   gateway JwtAuthGlobalFilter: signature + expiry, reconciliation = ADMIN only, strips/sets X-User-*
   banking JwtAuthFilter: checks the SAME token again -> AuthContext (userId, role, customerId)
   banking controller -> AccessPolicy (admin only / owner or admin) -> service
```

The gateway rejects bad tokens early; banking never trusts the gateway and checks the token itself, so a request that
bypasses the gateway (port 8081) is still checked.

## Token

HS256 JWT, `PAYWATCH_JWT_SECRET` (at least 32 bytes) is the shared key. Library: **nimbus-jose-jwt 9.37.3** (one jar, signs and
verifies, only HS256 accepted, `none` and other algorithms are refused). Passwords: **BCrypt** from `spring-security-crypto`
(strength 10). Full Spring Security is not used in banking: one servlet filter (`JwtAuthFilter`) plus a request-scoped
`AuthContext` does the job with far less configuration.

| Claim | Meaning |
|---|---|
| `sub` | the `app_users.id` |
| `role` | `CUSTOMER` or `ADMIN` |
| `customerId` | the customer the user belongs to; absent (null) for the admin |
| `iat`, `exp` | issued at, expires 30 minutes later |

Login answer: `{token, tokenType:"Bearer", expiresInSeconds, role, customerId, displayName}`. A wrong password and an unknown
user give the **same** 401 (`Invalid username or password`) and take about the same time (a dummy BCrypt check runs for an unknown user).

## Users

Table `app_users` (migration `V7__app_users.sql`): `username` (unique; the customer's email, or `admin`), `password_hash`
(BCrypt), `role`, `customer_id` (null for the admin, unique for customers: one login per customer, a customer may own many accounts).
No hash is in SQL. `DemoUserSeeder` (an `ApplicationRunner`) creates, at every startup, the admin and one CUSTOMER login for each
customer that has none, from `PAYWATCH_ADMIN_PASSWORD` / `PAYWATCH_DEMO_PASSWORD`, and logs `event=DEMO_USERS_SEEDED count=N`.
Existing users are never touched, so changing the password in `.env` later does not change existing logins.
(All seeded customers share one hash, computed once: hashing hundreds of customers one by one would slow the startup.)
`POST /api/v1/customers` (admin) creates the customer and its login in one transaction.

## Who can call what

"Own" = the customer id in the token. The admin may do everything below.

| Endpoint | No token | CUSTOMER | ADMIN |
|---|---|---|---|
| `POST /api/v1/auth/login` | public | public | public |
| `/actuator/**`, swagger, `/v3/api-docs` | public | public | public |
| `/api/v1/reconciliation/**` on banking (internal, not routed by the gateway) | **public, see limits** | public | public |
| `GET /api/v1/customers` (list) | 401 | 403 | yes |
| `POST /api/v1/customers` (name, email, initialPassword) | 401 | 403 | yes (duplicate email: 409) |
| `GET /customers/{id}`, `GET /customers/{id}/accounts` | 401 | own only (else 403) | yes |
| `POST /customers/{id}/accounts` | 401 | own only, balance 0, no `initialDeposit` | yes, optional `initialDeposit` |
| `GET /accounts/{n}` | 401 | own: full account. Someone else's: `{accountNumber, holderName, currency}` only, no balance. Unknown: 404 | full |
| `GET /accounts/{n}/statement` | 401 | own only (else 403) | yes |
| `POST /accounts/{n}/deposits` | 401 | **403** (a customer must not create money) | yes |
| `POST /transfers` | 401 | `fromAccount` must be own (else 403); `toAccount` can be anyone | yes |
| `GET /transfers` (list all) | 401 | 403 | yes |
| `GET /transfers/{id}` | 401 | only if own account is sender or receiver | yes |
| `GET /ledger/trial-balance` | 401 | 403 | yes |
| `/api/v1/notifications/**` (gateway) | 401 | valid token is enough | valid token is enough |
| `/api/v1/reconciliation/run`, `/runs`, `/discrepancies` (gateway) | 401 | **403** | yes |

(`POST /accounts/{n}/deposits`, `GET /transfers/{id}` and the trial balance were not named in the Step 9A brief; they follow the
same rule: not own = refused.)

Denials are logged at WARN: `event=ACCESS_DENIED userId= role= path= reason=` (banking) and
`event=GATEWAY_AUTH_REJECTED status= path= reason= caller=` (gateway). Never a password, a hash or a token.

## Funding a new account

There is no funding shortcut: a new account starts with balance 0. Money gets in only through the existing cash deposit
(`DepositService`: DR 1000 Cash/Settlement, CR the account, one balanced journal entry). `POST /customers/{id}/accounts` with
`initialDeposit` (admin only) runs exactly that deposit after opening the account. A balance is never written without a journal entry.

## Configuration

| Variable | Used by | Meaning |
|---|---|---|
| `PAYWATCH_JWT_SECRET` | banking, gateway | HS256 key, at least 32 bytes, the same in both. Docker profile: the service **refuses to start** if it is missing or too short. Local profile: built-in development key and one `JWT_DEV_SECRET_IN_USE` WARN. |
| `PAYWATCH_ADMIN_PASSWORD` | banking | password of `admin`, used only when the admin user does not exist yet |
| `PAYWATCH_DEMO_PASSWORD` | banking | password given to customers that have no login yet |

They are set in `infra/.env` (git-ignored; copy `infra/.env.example`, which only has `change-me-...` placeholders). Nothing in the
repository contains a working password. Host-run (local profile) banking reads the same three variables from the shell
environment: export them before `mvn spring-boot:run`, with the same values as in `infra/.env`. If the admin or demo password is not
set, that login is simply not created (WARN `DEMO_USERS_SKIPPED`). The JWT secret falls back to a built-in development string only
outside Docker (WARN `JWT_DEV_SECRET_IN_USE`).

## Known limits (this is a learning project)

* **HS256 with one shared secret**: whoever knows it can mint tokens. A real system would use RS256/ES256 with a private key only in the auth service.
* **No refresh token, no logout, no revocation**: a token is valid until it expires (30 minutes). Changing a password or deleting a user does not end existing tokens.
* **Demo passwords** from `.env`, the same for every customer; usernames are guessable emails. The login rate limit (5/s per IP at the gateway) only slows guessing; there is no account lockout.
* **Internal endpoints are unauthenticated**: banking's `/api/v1/reconciliation/**` (used by reconciliation-service) is not routed by the gateway but has no token check; it relies on network isolation. Anyone who can reach port 8081 directly can read it. (Port 8081 is published to the host in this compose file.)
* **Notifications ownership is deferred**: any signed-in user can read any account's notifications through the gateway (a token is required, the account is not checked). Reconciliation-service and notification-service do not check tokens themselves.
* **Customer list** (`GET /customers`) is admin only now, but the minimal account view still reveals the holder's name to any signed-in user (needed to verify a recipient).
* **Browser storage**: the UI keeps the token in sessionStorage (Step 9B). Any XSS bug could read it; an httpOnly cookie would be safer but needs CSRF protection.
* **HTTP, not HTTPS**: tokens travel in clear text on localhost. Use TLS in front of the gateway for anything real.
* **A customer can still see the transfer-note and counterparty of own transfers** in the statement; that is intended.

## The web UI (Step 9B)

* The sign-in form calls `POST /api/v1/auth/login`; the answer (`token`, `role`, `customerId`, `displayName`, `expiresInSeconds`) is kept in
  **sessionStorage** with the expiry time. Every call sends `Authorization: Bearer <token>`.
* **Expiry**: a stored session past its expiry time counts as signed out; a timer ends the session when the 30 minutes are over; any
  401 (not from the login call) clears the session and shows the sign-in page with "Your session has expired. Please sign in again."
  A payment that gets 401 is never retried; nothing reached the ledger.
* **XSS risk**: sessionStorage is readable by any script on the page. A single XSS bug would expose the token (valid up to 30 minutes).
  The UI has no `dangerouslySetInnerHTML`, no third-party scripts and React escapes output, but this is a known limit; an httpOnly cookie
  would hide the token from scripts but then needs CSRF protection. The token is in this tab only (not shared with other tabs, gone when it closes).
* **Sign out** only forgets the token in the browser: there is no revocation, so a copied token still works until it expires.
* The UI only hides what a role cannot use; the rules are enforced by banking-service and the gateway.

## Tests

* banking: `SecurityIntegrationTest` (login ok / wrong password / unknown user, missing, expired, tampered and unsigned tokens, own vs other statements, minimal account view, transfers from someone else's account, admin-only endpoints, admin creates a customer who can log in, duplicate email 409, two accounts, funding), `DemoUserSeederIntegrationTest`. All other integration tests send an admin token (`AbstractIntegrationTest.adminBearer()`).
* gateway: `GatewayAuthTest`; the other gateway tests send an admin token.
* UI (Step 9B, Vitest): `auth/session.test.ts`, `auth/login.test.tsx`, `api/client.test.ts`, `api/transfer.test.ts` (401/403), `customer/recipient.test.ts`, `admin/accountAdmin.test.ts`.

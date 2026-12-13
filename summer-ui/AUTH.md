# Summer UI browser authentication (#85)

Summer UI uses the `summer-ui` public client from Summer Sample. `oidc-client-ts`
performs Authorization Code + PKCE (S256), state, nonce, code exchange, and ID
Token validation. The browser sends credentials only through Spring Security's
standard `POST /login`, after obtaining the session's raw `GET /csrf` token.
The UI never calls the former mocked JSON login endpoint.

## Local integration

Start Summer Sample on its internal listener (8080 by default), then run
`yarn dev` in `summer-ui`. Open `http://127.0.0.1:5173/customer/drawer`. The
single browser-visible origin is `http://127.0.0.1:5173`; Vite proxies
`/api/**`, the OIDC protocol paths, `/csrf`, and only `POST /login` to the
internal Spring service. It serves `GET /login` and `/oauth2/callback` as SPA
routes. The default Sample issuer, redirect URI, and post-logout URI all use
the UI origin; override them together when using another public origin.
The browser does not need to open port 8080 directly.
Set `SUMMER_BACKEND_ORIGIN` before starting Vite when the backend does not
listen on the default `http://127.0.0.1:8080`. Set `VITE_ENABLE_MOCK=false` for
integrated browser acceptance; it disables the upstream example mocks while
leaving their default development behavior available for template demos.

The authority, client ID, callback URI, and post-logout URI can be set with
`VITE_OIDC_AUTHORITY`, `VITE_OIDC_CLIENT_ID`, `VITE_OIDC_REDIRECT_URI`, and
`VITE_OIDC_POST_LOGOUT_REDIRECT_URI`. For production, deploy the frontend and
backend behind one HTTPS origin and route the same paths to their respective
services. Do not place credentials or a client secret in Vite variables.

## Recovery and storage

The validated OIDC transaction holds the pre-login relative route, including
query and hash. A successful callback navigates within the SPA so its in-memory
user survives. Only OIDC transaction state and an allowlisted
Customer draft use `sessionStorage`; access and ID Tokens stay in
`oidc-client-ts`'s in-memory user store. Create recovery stores the three form
fields. Edit recovery also stores the target username and original email/name
and the Drawer/Modal mode so the restored form can calculate a minimal PATCH
and reopen the same form. The draft remains until
the user saves or discards it. Callback failure and logout clear transaction
and draft state. Reloading a protected route starts a new PKCE flow; no write
request is replayed. UserInfo is not requested.

When an in-memory token expires or has at most 30 seconds left, callers
share one silent PKCE request using the browser session. This also covers
tabs that wake after expiry. Unchanged identity and membership preserve the
active tenant and unsaved form guards. If renewal fails, the console can
use the old token only until it expires, then falls back to interactive
login. Business API 401 responses retain their bounded recovery path.

## Verification and rollback

- `yarn test`: baseline contract and route/draft recovery tests.
- `yarn typecheck`, `yarn lint`, `yarn lint:style`, `yarn build`: frontend gates.
- `./gradlew :summer-manage-server:test --tests '*PublicClientPkceIntegrationTest'`:
  server code exchange with S256, claims, and raw CSRF response.
- `SUMMER_E2E_PASSWORD_FILE=/path/to/private-file yarn test:e2e:auth`:
  with the real backend, Vite, and Chrome running, checks login, original route,
  empty token storage, OIDC logout, and rejection of missing state, mismatched
  nonce, and altered verifier. The password file is private, untracked, and not
  printed by the test.
- Desktop (1365×800) and narrow (390×844) login screenshots were rendered and
  checked for legible text, form visibility, and overflow; the narrow layout
  hides the baseline promotional banner.

On 2026-09-30, the frontend recovery suite passed 3/3, typecheck and stylelint
passed, lint exited with 0 errors and 40 existing example-page warnings, and
the production build passed. The backend PKCE integration class passed 2/2.
The browser suite passed the successful login/logout path and three invalid
callback variants against Summer Sample's H2-backed local process. PostgreSQL
and the later Customer UI flows are covered by the #93 deployment acceptance
record in `docs/guides/summer4-deployment-93.md`.

The #85 implementation can be reverted as one commit. Stop the UI and backend
first, revert that commit, reinstall with the prior `yarn.lock`, and restart.
The backend public client from #80 remains available; reverting #85 restores
only the frontend's prior placeholder routes and mock login baseline.

## Browser activity and idle expiry

The top-level UI checks every five minutes for trusted keyboard, pointer,
wheel, touch and input events in visible pages. With new activity it calls
`GET /api/v1/session` using the session cookie alone. When activity resumes
after 25–30 minutes it checks immediately to avoid missing the server deadline.
A 401 returns to login. Network failures are retried at the next check.

Same-origin tabs share the last activity and acknowledged activity times
in local storage, keyed by a digest of the OIDC session identity. Silent
renewal, background requests and visibility changes do not count as activity.
By default the UI initiates OIDC logout after 30 minutes without input and checks the
deadline again on wake. Suspended tabs cannot run timers until resumed.
The server enforces the 30-minute idle deadline for both the cookie and
bound access tokens. The activity request includes elapsed milliseconds
since the last input so the reporting interval does not extend the deadline.

Selecting **Remember me for 7 days** sends `rememberMe=true` with the password
form. After any required second factor, the server persists the session cookie
and sets a fixed seven-day deadline. The ID Token carries this deadline as
`summer_remember_until` in ISO 8601 UTC format. Activity and silent PKCE renewal
leave it unchanged. The shared activity record can prompt a single PKCE
attempt when reopening the login page. Only the server can authorize it.

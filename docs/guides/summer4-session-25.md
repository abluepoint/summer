# T25 shared login sessions

The sample application keeps the browser's servlet-session cookie and projects its authenticated context into Redis when `summer.sample.session-index.enabled` and `summer.security.storage.session=redis` are enabled. Redis records use a SHA-256 session reference, a principal index, an expiry, the client identifier, and the serialized claims/authorities needed to rebuild the security context. Raw servlet session IDs and bearer tokens are never returned by the session APIs or stored in the index.

`GET /api/v1/sessions` lists the caller's sessions when `platform.capabilities.read` is present. Inspecting another principal also requires a platform role granting the account-list interface (GET /api/users). `DELETE /api/v1/sessions/{sessionRef}` requires `platform.capabilities.write` and the managed revoke interface permission and marks the server session `REVOKED`. The response reports `jwtStatus: BOUND_TOKENS_REVOKED`. All console access tokens for that session fail their next authentication check. Revoking another account’s session also requires a platform role granting PATCH /api/users/{username}. `DELETE /api/v1/session` is idempotent and revokes the current server session before invalidating the servlet session.

The Redis client is bounded by timeout, retry, and circuit-open properties. Management operations fail with `503 SUMMER_SESSION_STORE_UNAVAILABLE` and preserve `X-Request-Id` when the index cannot be reached. Session records expire with the servlet session timeout, and stale principal-index members are removed while listing.


## Console access tokens and inactivity

With Redis session storage, the authorization code carries the authenticated login's SHA-256 session reference. The token endpoint checks the original reference and subject before issuing a `summer-ui` access token. Each resource request checks the signed `summer_session_ref` against the current active record, subject and expiry. A different cookie cannot substitute for the referenced session. Pre-upgrade console tokens without a binding require a new authorization flow. Application `client_credentials` tokens remain independent of login sessions.

By default, the login index expires 30 minutes after the last reported user input. Cookie reads, Bearer requests and silent authorization do not move that deadline. Only the same-origin cookie request to `GET /api/v1/session` with `X-Summer-Activity-Age-Ms` reports activity. The server subtracts the elapsed milliseconds from its own time and ignores older reports. A report cannot recreate an expired or revoked session. The browser observes input, so the server cannot independently verify a physical gesture.

With [Remember me](../adr/0050-remember-browser-login-for-seven-days.md), the session cookie persists for seven days after successful authentication. The login index enforces that same fixed deadline for cookie and bound token requests. Activity updates the last seen time without extending the deadline.

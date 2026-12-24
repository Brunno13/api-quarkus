# Token lifecycle

## Production profile

[`POST /auth/login`](../README.md#production-login-and-jwt-key-configuration) opens a new session.
`POST /auth/refresh` accepts a JSON object with the single-use `refreshToken` and needs no
Authorization header. Both return `accessToken`, `tokenType` (Bearer), `expiresIn`,
`refreshToken`, `refreshTokenExpiresAt`, `sessionExpiresAt` and `user`. No cookie is issued.
The development and test mock credentials cannot establish a production session.
All four auth routes send `Cache-Control: no-store` and `Pragma: no-cache`.

Each refresh token contains 256 random bits encoded as unpadded Base64url. MongoDB stores
only SHA-256 hashes. Both deadlines use UTC at BSON millisecond precision. JWT NumericDate remains in seconds. `sessionExpiresAt` stays fixed
(default 30 days from login). `refreshTokenExpiresAt` is the earlier of that deadline
and the idle deadline (default 7 days from login or the latest successful rotation).
Ordinary API calls do not reset inactivity. The server checks expiry independently of TTL cleanup.
After 10,000 successful rotations the next exchange ends the session and requires login.
This bounds each session's history while keeping every consumed hash available for replay detection.

`GET /auth/session` requires a Bearer JWT with an active persisted session and returns
`user`, `sessionId` and the absolute `expiresAt`. `POST /auth/logout` uses the same
credentials and returns `204` even if the stored session is already revoked (after
confirming persistence). Both routes return `401` for an invalid JWT or a legacy JWT
without `sid`. In `GET /auth/session` (and every other protected endpoint), a revoked,
expired or missing session returns the standardized `401` (`code: "SESSION_REVOKED"`).
In `POST /auth/logout`, a missing or foreign session returns `404`. Sign in again to
upgrade legacy credentials.

Send the access token in the `Authorization` header using the Bearer scheme over
HTTPS. Keep it out of URLs, logs, analytics and ordinary application storage.
Possession is sufficient to present a [Bearer token](https://www.rfc-editor.org/rfc/rfc6750#section-1.2).
The API accepts repeated requests with a valid token, including requests from
another client holding a copy. It does not detect access-token replay.

### Validity and client behavior

- **Lifetime.** `expiresIn` is the number of seconds from issuance, equal to
  `exp - iat`. Both claims are Unix timestamps in seconds. The default is 900
  seconds and the supported range is 1–3600. Requests never move the deadline.
- **Expiration.** Stop using the token at its nominal expiration. Network
  latency can reduce the remaining lifetime when the login response arrives.
  The verifier allows [clock skew](https://quarkus.io/guides/security-jwt/)
  for clock differences. The default is 60 seconds. An explicit
  `MP_JWT_VERIFY_CLOCK_SKEW=0` enforces strict expiry. Keep this setting
  consistent across replicas. Never add the tolerance to the client's timer.
- **Renewal.** Rotate once and save the complete replacement atomically. A malformed
  request returns 400. A rejected refresh returns 401. Reuse revokes the active chain.
  Expired credentials are rejected even if their documents still exist.
- **Logout.** Call the server with the access JWT, then clear local credentials.
  If the server cannot confirm logout, local removal alone leaves renewal unconfirmed.

| Result | Client action |
|---|---|
| Protected request returns 401 | Refresh once if eligible. If renewal fails, sign in again. Never loop. |
| Protected request returns 403 | Check permissions or browser origin policy. Repeating the login is not a general fix for denied access. |
| Login returns 401 | Show a generic credentials error. |
| Login returns 429 | Observe `Retry-After` in seconds before trying again. |
| Login returns 400 or 500 | Follow the [login error contract](../README.md#production-login-errors). No usable token pair was returned. |

### Already issued tokens

The verifier checks the signed claims and configured keys on each protected
request. Authorization uses the roles in `groups` at issuance. An endpoint can
still apply its own resource checks.

| Event | Effect on an outstanding access token |
|---|---|
| Another login or refresh of the same active session | Other copies belonging to still-active sessions remain usable until expiry. |
| Logout, session revocation, reuse detection or password change (other sessions) | **Immediately blocked** with `401` (`code: "SESSION_REVOKED"`) on every protected endpoint by `ActiveSessionIdentityAugmentor`. |
| Role change (without revoking the session) | The signed claims in `groups` remain intact until refresh or revocation. Login and refresh read current roles. |
| Restart or change to `APP_AUTH_JWT_ACCESS_TOKEN_TTL_SECONDS` | The original expiration remains in force. The new lifetime applies only to newly issued tokens. |
| Change to verifier tolerance | The new tolerance applies when validating outstanding tokens. |
| Change to trusted issuer or audience | Tokens that no longer match are rejected. |
| RSA key rotation | Earlier tokens remain eligible while their verification key is trusted. Removing that key rejects every token that needs it. |

Because active-session validation runs on every protected request in `prod`, revoking
a session or changing the password immediately invalidates access for revoked sessions.
For signing-key compromise, follow the [emergency key removal procedure](../README.md#jwt-cutover-and-rsa-key-rotation)
on every replica. This affects all clients using that key.

## Mobile client requirements

1. Store the credential pair, account binding and deadlines as one secure record.
   Use iOS Keychain or Android Keystore-backed encrypted storage. Never place tokens
   in ObjectBox, ordinary preferences, backups, crash reports, analytics or logs.
2. On restart, read the secure record. If the effective refresh deadline has passed,
   clear it and ask for login. Otherwise use a valid access JWT to call
   `GET /auth/session`. If the JWT expired, rotate once first. Confirm the returned
   identity and session before restoring authenticated state. A transient lookup
   failure leaves identity unconfirmed. A legacy JWT without `sid` requires login.
3. Serialize exchanges per session. All waiting requests share one refresh result.
   Replace both credentials and deadlines atomically. Discard late results after
   logout or account change. Retry a protected call at most once and only when
   replaying it is safe. Never intercept login, logout or refresh to renew recursively.
4. An exchange consumes exactly one credential. Reuse revokes its active chain,
   including the latest replacement. Other logins are independent. If the response
   is lost or secure storage fails, forget the pair and sign in again. Never
   resubmit the old credential. A signing failure after rotation triggers revocation.
   Even if MongoDB becomes unavailable before that write, the original hash remains
   consumed. Rolling it back would permit reuse.
5. For logout, cancel queued refreshes, send the JWT once to `POST /auth/logout`
   and clear all local state even when offline. A 204 confirms revocation. An
   unavailable API, timeout or invalid JWT leaves remote revocation unconfirmed.
   Tell the user when this happens. Never retain a credential just to retry logout.

| Result | Recovery |
|---|---|
| 400 on login or refresh | Correct the input or client payload. Do not loop. Start a new login if the stored record is unusable. |
| 401 on login or refresh | Show a generic login failure or clear the rejected refresh session and sign in again. |
| 401 with `code: "SESSION_REVOKED"` | Session is no longer active. Immediately clear local tokens/state and redirect to login without calling `/auth/refresh`. |
| 401 on identity or protected calls (without `SESSION_REVOKED`) | Only a client with a usable refresh credential can rotate once. An old JWT without `sid` requires login. |
| 403 on protected calls | Respect the denial. Do not trigger refresh. |
| 404 on logout | The session does not exist for this user. Clear local state. A missing business resource on other routes does not imply session expiry. |
| 429 on login | Respect Retry-After in seconds. Avoid automatic attempts. |
| 500 or transport failure | Login may be retried by the user. On refresh assume the credential may be consumed. Require a new login. Retry identity lookup with bounded backoff. Always finish local logout. |

## Active sessions and password change (AQK-13)

All four routes below require a valid Bearer JWT with a canonical `sub` and `sid`
claim, and return `Cache-Control: private, no-store` and `Pragma: no-cache`:

- `GET /auth/sessions` — returns `{"sessions": [...]}` for the caller's active
  sessions ordered by `lastUsedAt` descending (`id`, `current`, sanitized
  `userAgent`, verified peer `ipAddress`, `createdAt`, `lastUsedAt`, `expiresAt`).
  Requires the caller's current session to be active (`401 SESSION_REVOKED` otherwise).
- `DELETE /auth/sessions/{id}` — revokes any session owned by the caller,
  including the caller's own session (`204`). Self-revocation is idempotent on
  retries; revoking another session requires the caller's current session to be
  active (`401 SESSION_REVOKED` otherwise). Invalid UUIDs return `400`; unknown or
  third-party IDs return `404`.
- `DELETE /auth/sessions` — revokes all other active sessions (`204`). Passing
  `?includeCurrent=true` performs a global logout (`204`). Any value other than
  `true` or `false` returns `400`.
- `PUT /auth/password` (`prod` only) — accepts `{"currentPassword", "newPassword"}`.
  Validates the new password policy (at least 15 Unicode code points, at most
  72 UTF-8 bytes, different from current → `400`), reserves rate-limit capacity
  before BCrypt verification using the **same** `login_rate_limit_windows`
  buckets as `POST /auth/login` (`429` + `Retry-After`), verifies the current
  password (`401` on mismatch), updates the BCrypt hash (cost 12, journaled),
  and revokes all **other** active sessions while keeping the current session
  active (`204`). Because credential update and bulk session revocation touch
  separate MongoDB collections, a transient failure on the second write leaves
  the new password active until other sessions are revoked or expire.

## Centralized active-session validation (AQK-26)

When `app.auth.sessions.enabled=true` (enabled in `prod`), `ActiveSessionIdentityAugmentor`
enforces an active persisted session on **every** authenticated endpoint before
authorization (`@RolesAllowed`), multipart parsing and resource execution.

- **Lookup:** queries `auth_sessions` directly by `_id` using a lightweight
  projection (`_id`, `userId`, `status`, `absoluteExpiresAt`, `idleExpiresAt`),
  never loading `usedTokenHashes` and without any in-memory cache.
- **Standardized `401` response:** when the session referenced by `sid` is
  revoked, expired, missing, owned by another user, or when the JWT lacks a
  canonical `sub`/`sid`, the API immediately aborts with `401 Unauthorized`,
  `WWW-Authenticate: Bearer error="invalid_token"`, `Cache-Control: no-store`,
  `Pragma: no-cache`, and:
  ```json
  {
    "title": "Unauthorized",
    "status": 401,
    "code": "SESSION_REVOKED",
    "detail": "Session is no longer active"
  }
  ```
- **Fail-closed:** if MongoDB fails during validation, the request is aborted
  with `500` and never admitted.
- **Idempotent logout exception:** `POST /auth/logout` and self-revocation
  `DELETE /auth/sessions/{currentSid}` pass through to the resource so it can
  verify ownership and ensure revocation is persisted before returning `204`.
- **Client handling:** on `401` with `code: "SESSION_REVOKED"`, clients should
  immediately clear local tokens/data and redirect to login without attempting
  refresh. On `401` without that code (e.g. expired access JWT), attempt one
  refresh via `POST /auth/refresh`.

Apply migration `V004__auth_sessions_user_index.js` after `V003` before deploying
this revision.

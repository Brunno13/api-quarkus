# Token lifecycle

## Production profile

[`POST /auth/login`](../README.md#production-login-and-jwt-key-configuration) opens a new session.
`POST /auth/refresh` accepts a JSON object with the single-use `refreshToken` and needs no
Authorization header. Both return `accessToken`, `tokenType` (Bearer), `expiresIn`,
`refreshToken`, `refreshTokenExpiresAt`, `sessionExpiresAt` and `user`. No cookie is issued.
The development and test mock credentials cannot establish a production session.
All four auth routes send `Cache-Control: no-store` and `Pragma: no-cache`.

Each refresh token contains 256 random bits encoded as unpadded Base64url. MongoDB stores
only SHA-256 hashes. The two deadlines are UTC timestamps. `sessionExpiresAt` stays fixed
(default 30 days from login). `refreshTokenExpiresAt` is the earlier of that deadline
and the idle deadline (default 7 days from login or the latest successful rotation).
Ordinary API calls do not reset inactivity. The server checks expiry independently of TTL cleanup.
After 10,000 successful rotations the next exchange ends the session and requires login.
This bounds each session's history while keeping every consumed hash available for replay detection.

`GET /auth/session` requires a Bearer JWT and returns `user`, `sessionId` and the absolute
`expiresAt` for an active session. `POST /auth/logout` uses the same credentials and returns
204 even if the stored session is already revoked. Both routes return 401 for an invalid JWT
or a legacy JWT without `sid`, and 404 for a missing or foreign session. Identity lookup
also returns 404 for an inactive session. Sign in again to upgrade legacy credentials.
Clients that ignore additional login fields can continue using access tokens alone.
The older v1.1.0 server only supports login.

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
| Login returns 400 or 500 | Follow the [login error contract](../README.md#production-login-errors). No new token was issued. |

### Already issued tokens

The verifier checks the signed claims and configured keys on each protected
request. Authorization uses the roles in `groups` at issuance. An endpoint can
still apply its own resource checks.

| Event | Effect on an outstanding access token |
|---|---|
| Another login, refresh, reuse detection or logout | Other copies remain usable. Multiple tokens can be valid simultaneously. |
| Password change, administrator recovery or role change | The signed claims remain intact. An old ADMIN token can still authorize administrative requests after a downgrade. Login and refresh read current roles. |
| Restart or change to `APP_AUTH_JWT_ACCESS_TOKEN_TTL_SECONDS` | The original expiration remains in force. The new lifetime applies only to newly issued tokens. |
| Change to verifier tolerance | The new tolerance applies when validating outstanding tokens. |
| Change to trusted issuer or audience | Tokens that no longer match are rejected. |
| RSA key rotation | Earlier tokens remain eligible while their verification key is trusted. Removing that key rejects every token that needs it. |

For example, a token issued at 12:00 UTC with a 900-second lifetime expires at
12:15. A password change at 12:05 and a second login at 12:06 leave that
deadline unchanged. Operators must also account for verifier tolerance when
estimating the last possible acceptance time.

If a credential or token is compromised, contain access while existing JWTs
can still be accepted. Password replacement alone cannot invalidate a copy.
For signing-key compromise, follow the [emergency key removal procedure](../README.md#jwt-cutover-and-rsa-key-rotation)
on every replica. This affects all clients using that key.

## Mobile client requirements

1. Keep refresh credentials in platform secure storage. Exclude tokens from
   ObjectBox, logs, backups of ordinary application data and diagnostics.
2. A refresh credential is single-use. A successful exchange consumes it
   atomically, issues a new access token and replaces the refresh credential.
   All replacements descended from the same login form one session's chain.
3. Reuse of a consumed refresh credential rejects the exchange and revokes
   that chain, including its most recent replacement. Require a new login for
   the affected session. Other sessions remain independent. This follows the
   [refresh rotation guidance in RFC 9700](https://www.rfc-editor.org/rfc/rfc9700#section-4.14.2).
4. Serialize refresh attempts per session. Two concurrent exchanges cannot
   both succeed. If the result of an exchange is lost, do not blindly retry
   the old credential. Require sign-in if the replacement cannot be recovered.
5. Logout revokes further refresh for the current session and clears local
   credentials. A local deletion alone cannot confirm server revocation.

## Planned device management (2.24)

Session listing and remote revocation of one or all devices remain planned.
Current logout prevents renewal for the current session. JWTs already issued
remain subject to normal verification, including expiry and clock skew.

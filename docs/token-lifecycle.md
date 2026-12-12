# Token lifecycle

## Current production contract

Only [`POST /auth/login`](../README.md#production-login-and-jwt-key-configuration)
issues an access token. The development and test mock returns a nonfunctional
example. The production response contains `accessToken`, `tokenType` (`Bearer`),
`expiresIn` and `user`. It supplies neither a refresh token nor a session cookie.
Login POST responses include `Cache-Control: no-store` and `Pragma: no-cache`.
Clients and reverse proxies must not persist the token response in HTTP caches.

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
- **Renewal.** Ask the user to sign in again. Never submit an access token as a
  refresh credential, store the user's password for silent login or retry a
  rejected request indefinitely.
- **Logout.** Discard the local token and clear authenticated client state.
  There is no server logout, per-token denylist, refresh or device API today.

| Result | Client action |
|---|---|
| Protected request returns 401 | Discard the rejected token and request a new login. A token can be rejected before its expected deadline. |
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
| Another login or local logout | Other copies remain usable. Multiple tokens can be valid simultaneously. |
| Password change, administrator recovery or role change | The signed claims remain intact. An old ADMIN token can still authorize administrative requests after a downgrade. A new login reads the current roles. |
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

## Planned contract for future releases

The following rules define future behavior. No routes or response fields for
these operations are available in the current release.

### Login, refresh and logout with Flutter (2.22)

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

### Device sessions and revocation (2.24)

Users can list only their own sessions. Revoking one session stops refresh
for that session. Global logout stops refresh for all of the user's sessions.
Clients must reflect the revoked state and request sign-in when needed.

**Residual access applies to both phases.** Rotation, reuse detection, logout
and session revocation prevent further renewal within their scope. Previously
issued access JWTs remain subject to the validation rules above until expiry
or loss of trust. Immediate per-session invalidation of access JWTs would
require a separate change to the verifier.

Refresh credential format, lifetimes, wire schemas and device metadata remain
implementation decisions for those phases.

# ⚡ API Quarkus (Kotlin) 

Reusable **Kotlin + Quarkus REST API starter** for mobile and web backends. Designed to be forked into independent production projects, with a feature-first modular monolith, clear architecture boundaries, environment-based configuration, and an incremental quality and security strategy.

> **Current target version: `1.6.0` (December 2026)** — latest published stable release deployed in production is **`v1.5.0`** (Java 21 fast-jar and two `linux/arm64` OCI images: JVM and Quarkus Native Image, delivered automatically via protected version tag). The upcoming `1.6.0` release adds centralized active-session enforcement (`401 SESSION_REVOKED`, AQK-26), automatic versioned MongoDB migrations on `prod` startup (AQK-25), and reduced worker rebuild scope on the build host.
>
> **Production validation** — The private reference production deployment runs the verified `v1.5.0` Native ARM64 image by digest (`v1.1.0` established the initial AQK-10 baseline). Persistent MongoDB storage, TLS, external secrets, authenticated HTTP flows, self-profile/avatars, device session management, password change, and operational monitoring have been validated. Definitive backups and full disaster recovery remain outstanding.
>
> **CI and deployment** — Woodpecker reports nine individual workflows and a [quality summary](#coverage--quality-gates) on pull requests and pushes to `main`. Production deployment requires separate configuration and approval. Forks must configure their own runner, publisher and branch protection.

---

## 🚀 Key Features

- **Credential Persistence and Provisioning:** BCrypt (cost 12), isolated `UserCredential` domain, MongoDB repository and migrations, ADMIN-only initial provisioning, and verified credential-based production login.
- **First ADMIN Bootstrap:** One-time interactive Quarkus command-mode entrypoint (not an HTTP route), with exclusive MongoDB reservation, fail-closed writes, and separate JVM packaging.
- **Reusable Backend Foundation:** Start a new API from a fork without coupling business code to a specific product or hosting environment.
- **Modular Architecture:** Feature-first organization with pragmatic Clean Architecture (`api`, `application`, `domain`, `infrastructure`).
- **REST & API Documentation:** Quarkus REST, Jackson, Bean Validation, OpenAPI / Swagger UI.
- **Dependency Injection:** CDI / Arc with constructor-based dependencies.
- **Persistence Foundation:** MongoDB Panache Kotlin, domain repository contracts, normalized e-mail addresses, and explicit versioned index migrations.
- **User Administration API:** `GET /users/{id}`, `POST /users` and `PUT /users/{id}/credentials` with `ADMIN` authorization, use-case isolation, input validation, and HTTP 200/201/204/400/401/403/404/409 contracts.
- **Development Bootstrap:** Local Quarkus dev mode and current unit/API tests run without requiring Docker or a database.
- **Authentication** uses a mock in `dev`/`test` and persisted MongoDB + BCrypt login in `prod`. Production issues bounded RS256 JWTs with an issuer, audience and key ID, supports staged RSA key rotation and enforces RBAC.
- **Production Login Rate Limiting:** Shared MongoDB fixed-window quotas per normalized e-mail and network origin, HMAC-SHA256 pseudonymous keys, TTL cleanup, fail-closed admission and generic HTTP `429` / `Retry-After`.
- **Enforced PR Quality & Security:** Self-hosted Woodpecker required checks for Spotless/ktlint, Detekt, ArchUnit architecture tests, JaCoCo line/branch coverage, PMD CPD Kotlin duplication, Gitleaks secret scanning, OpenGrep SAST, Trivy, and a fail-closed consolidated status. Standard `check` remains database-independent.
- **Portable Delivery:** Distribute the complete `quarkus-app/` directory as a fast-jar archive, or pull the JVM or JVM-free Native image by digest on Linux ARM64.
- **Production Operations:** Validated private deployment by digest, persistent MongoDB storage, external secrets, TLS and trusted-proxy handling, health/liveness/readiness, restricted access logging and external monitoring. Manual encrypted backups, isolated restoration, persistence after container recreation and same-release JVM fallback/Native rollback have been validated.

---

## 🗺️ Project Roadmap

### ✅ Completed (validated checkpoints)

- [x] **AQK-10 — Private production deployment (2026-12-16)** — Deployed the verified `v1.1.0` Native ARM64 image by digest without rebuilding. Validated persistent MongoDB storage, both migrations, external secrets, first-ADMIN bootstrap, HTTPS, trusted-proxy handling, authentication, RBAC, user creation, credential provisioning, rate limiting, container recreation, manual encrypted backups, isolated restoration, JVM fallback and rollback to Native. Readiness monitoring was configured and temporary validation resources were removed. The activity was closed with definitive backups and full disaster recovery explicitly deferred.
- [x] **AQK-9 — ARM64 delivery (2026-12-15)** — All ten checks passed on the release commit. The JVM and Native images passed isolated HTTP tests under QEMU and on physical ARM64. The protected `v1.1.0` tag promoted the JVM package and both OCI manifests from the same build. The published package files and image digests matched the approved candidates.
- [x] **AQK-16 — enforced quality, architecture, and security gates (2026-11-24):** Eight required Woodpecker PR status contexts (seven independent checks plus `quality-summary`) passed at restored commit `223eccc`. Added Spotless 8.10.4 / ktlint 1.8.0, seven ArchUnit 1.5.1 rules (`ARCH000`–`ARCH006`), PMD CPD 7.29.0 blocking Kotlin production duplications at **60 tokens** (73 files in the validated baseline), JaCoCo verification (**LINE ≥75%, BRANCH ≥68%**), and the existing Detekt/Gitleaks/OpenGrep/Trivy gates. Controlled regressions demonstrated blocking and recovery; temporary failure fixtures were reverted. The MongoDB integration suites and Native Image/release paths remain separate.
- [x] **Phase 2.15 — production login rate limiting:** admission before BCrypt/JWT, configurable independent identity/origin quotas, shared atomic MongoDB counters with a TTL index and externally supplied HMAC-SHA256 key, generic `429` with `Retry-After`, and fail-closed store failures. Private Docker/MongoDB HTTP E2E validated both negative attempts and a real bootstrapped ADMIN login (200), JWT RS256 and RBAC, invalid password (401), identity/origin blocking (429), HMAC/TTL counter shape and audited cleanup of both disposable databases. `clean check`, `quarkusBuild` and whitespace validation passed on **2026-11-16**; tagged MongoDB JUnit tests remain a separate task.
- [x] Implemented and validated a one-time first-ADMIN CLI: explicit database confirmation, hidden password input, `prod` profile, HTTP-disabled command-mode artifact, and permanent MongoDB `_id` reservation with journal-acknowledged credential storage. **150/150** standard tests and **7/7** dedicated MongoDB bootstrap integration tests passed. Separate disposable-container E2E validated creation of the ADMIN, rejection of a second attempt without data changes, persisted ADMIN login (200), RS256 JWT signature and ADMIN authorization (200), rejected missing token and bad password (401), and audited database cleanup.
- [x] Implemented real `prod` `POST /auth/login`: normalized e-mail lookup, persisted BCrypt credential verification, RS256 signing (`sub` UUID / `groups` roles), external PKCS#8 private/public PEM matching, CDI startup validation and generic 401 for invalid credentials. `dev`/`test` retain their isolated mock.
- [x] Validated production login with **119/119** standard tests, a successful `quarkusBuild`, startup smoke tests for valid/missing/mismatched keys, and a disposable MongoDB HTTP E2E run with signed tokens and USER/ADMIN RBAC checks. Test credentials, keys, database, and staging files were cleaned up.
- [x] Validated the existing `POST /users`, `PUT /users/{id}/credentials`, `GET /users/{id}`, and production `POST /auth/login` in an isolated MongoDB HTTP E2E run, including startup, 401/403/409 responses, JWT signature/claims, and cleanup (at the time, the ADMIN token was test-generated; persisted ADMIN login was covered later in phase 2.14).
- [x] Implemented ADMIN-only initial credential provisioning through `PUT /users/{id}/credentials`, with 5 application tests, 8 HTTP tests, and 5 signed RS256 JWT HTTP tests. The **phase 2.12 baseline** passed 75 standard tests.
- [x] Implemented BCrypt password hashing (cost 12, five tests), separate credential domain (three tests), MongoDB mapping (five tests), and credential repository (four MongoDB 8.0.32 integration tests). Validated V002 migration, idempotency, uniqueness, and negative scenarios using disposable test databases.
- [x] Kotlin / Gradle Kotlin DSL / Quarkus project bootstrap and feature-first structure.
- [x] Quarkus REST, Jackson, CDI, Bean Validation, Swagger/OpenAPI, Health, and `GET /status`.
- [x] `POST /auth/login` as a **development/test-only mock**, with a standardized HTTP 401 response for invalid credentials.
- [x] Local `dev`/`test` profiles run database-independent code and tests without Docker.
- [x] Four unit tests (`LoginUseCaseTest`) and four HTTP tests (`AuthResourceTest`): **8 passed, 0 failures**.
- [x] `clean check` and JVM packaging validated after upgrades to **Gradle 9.8.1**, **Quarkus 3.40.1 LTS**, **Kotlin 2.4.10**, and **Java 21**.
- [x] Java 21 bytecode verified (`major version: 65`); toolchain upgrade pushed in commit `8d5fa0b`.
- [x] Mock login returned HTTP 404 in a local `prod` JVM smoke test after the MongoDB persistence migration.
- [x] Replaced legacy SQL dependencies with **MongoDB Panache Kotlin** and implemented `User`, `UserRepository`, document mapping, and a repository adapter.
- [x] Normalized user e-mail addresses and validated `db/migrations/V001__users_email_unique.js` against MongoDB 8.0, including idempotency and negative paths.
- [x] Validated `mongoIntegrationTest` against MongoDB 8.0: **5 JUnit tests, 0 failures**, covering creation and retrieval, missing UUID/e-mail lookups, normalization, unique-index duplicate rejection (`11000`), roles, and BSON identity.
- [x] Implemented and unit-tested `CreateUserUseCase`, `GetUserByIdUseCase`, and `GetUserByEmailUseCase`, with normalized e-mail validation and default `USER` assignment on creation.
- [x] Implemented `GET /users/{id}` and `POST /users`, protected by `@RolesAllowed("ADMIN")`; **11 HTTP tests** cover 200/201 success paths, 401/403 authorization, 404 missing users, 400 validation, and 409 duplicate e-mail handling.
- [x] Added `quarkus-smallrye-jwt-build` and validated **5 real RS256 JWT HTTP tests** without `@TestSecurity`: ADMIN 200, USER 403, wrong issuer 401, altered signature 401, and expired token 401. Signing/verification keys are automatically supplied in the test environment; this does not establish a production login flow.
- [x] Previously validated external RSA 3072 JWT verification in a `prod` JVM smoke test (before production login existed): `/status` 200, mock `/auth/login` 404, protected endpoint without JWT 401, valid USER JWT 403, and tampered JWT 401.
- [x] Generated a **Linux ARM64 Native Image** with Mandrel 25 via QEMU, then validated startup, `/status`, `/q/health`, and MongoDB connections in a **JVM-free UBI Micro** container.
- [x] Built the ARM64 Docker image with `Dockerfile.native-arm64`; verified the packaged binary matches the compiled executable by SHA-256.
- [x] Define and validate a public [template identity manifest](template/identity.json).
- [x] Check project consistency and preview fork identity changes with `--check`.
- [x] Apply repeatable fork configuration with `--apply`.

### 🔜 Next Steps

#### Planned delivery phases

- [x] **AQK-11 — API + Flutter authentication (2.22):** Completed. The Flutter app uses the API for login and session management.
- [x] **AQK-12 — Account, profile and avatar (2.23):** Completed (`v1.3.0`). Authenticated users can edit their names and manage private PNG avatars via Garage S3.
- [x] **AQK-13 — Devices and sessions (2.24):** Completed (`v1.5.0`). Implemented device-aware session management, session listing (`GET /auth/sessions`), individual and bulk revocation (`DELETE /auth/sessions/{id}`, `DELETE /auth/sessions`), password change (`PUT /auth/password`), and `V004` compound index. Immediate access-JWT revocation across all protected endpoints (`401 SESSION_REVOKED`) was added in AQK-26 for `1.6.0`.
- [ ] **AQK-14 — End-to-end reusable templates (2.25):** Validate the integrated API and Flutter templates, including fork identity, authentication, profile management, OpenAPI contracts, CI/CD and deployment.

#### Outstanding improvements and operational follow-ups

These items are not additional authorized delivery phases or a prescribed implementation order.

- [ ] Implement self-service credential recovery. For first-ADMIN incidents, follow the [offline recovery procedure](docs/first-admin-recovery.md).
- [ ] Complete the production backup strategy, retention policy, post-cleanup backup and full disaster-recovery validation, including database accounts and runtime secrets.
- [ ] Validate operational RSA and HMAC rotation, secret lifecycle management and clock synchronization across deployment environments. Use safe, reproducible procedures; automation is optional where manual procedures suffice.
- [ ] Validate browser CORS behavior with integrated clients and deployment-specific origins.
- [ ] Verify recovery after a normal host reboot and validate upgrades and rollbacks between different application releases and database schema versions.
- [ ] Expand observability, metrics, tracing, abuse monitoring and controlled load testing as required; verify external alert delivery as an operational follow-up.
- [ ] Strengthen external enforcement of CI credential isolation and Docker socket access (AQK-18).
- [ ] Add Native Image build, runtime validation and publication for Linux x86-64 (`linux/amd64`) in a dedicated future phase; preserve the validated ARM64 path.

#### Continuous maintenance

- Maintain and periodically review enforced quality and security gates, dependency and scanner versions, coverage thresholds and exception policies; add focused regression tests when a gate changes.
- Extend persistence, API contracts and regression tests as new use cases are introduced.
- Preserve reproducible builds, immutable release artifacts and deployment-specific security controls.

---

## 🛠️ Tech Stack

| Area | Technology | Status |
|---|---|---|
| Language & Build | **Kotlin 2.4.10**, **Gradle 9.8.1**, **Java 21 bytecode** | Validated |
| Framework & DI | **Quarkus 3.40.2.1 LTS**, REST, Jackson, CDI / Arc | Validated |
| Validation & Docs | Hibernate Validator, SmallRye OpenAPI / Swagger | Configured |
| Database | **MongoDB 8.0 + Panache Kotlin (Repository pattern)** | V001–V004 required for active sessions |
| Authentication | Profile-scoped mock, persisted login, first-ADMIN CLI, BCrypt, SmallRye JWT Verify / Build, RBAC | External-key startup checks, one-time ADMIN bootstrap, persisted login, RS256 issuance and RBAC validated; staged RSA rotation supported, production rotation rehearsal pending |
| Login protection | MongoDB fixed-window rate limiting, atomic counters, TTL, HMAC-SHA256, HTTP 429 | Isolated E2E and deployed identity/origin quotas, TTL and forged-header resistance validated; scheduled HMAC rotation supported, production rotation rehearsal pending |
| Observability | SmallRye Health, JSON logging, external monitoring | Health/liveness/readiness and restricted access logging validated in private production; advanced observability and alert-delivery validation remain open |
| Testing | JUnit 5, Quarkus Test, REST Assured, test-security, ArchUnit 1.5.1, JaCoCo | Database-independent checks, seven MongoDB integration suites (`52` tests), HTTP E2E and ARM64 OCI E2E validated on every release tag |
| Quality & Security | Spotless 8.10.4 / ktlint 1.8.0, Detekt, ArchUnit, PMD CPD 7.29.0, JaCoCo, Gitleaks, OpenGrep, Trivy | Ten required PR checks, including the consolidated result |
| Native Image | Mandrel 25, Quarkus UBI9 Micro | JVM-free runtime validated on physical Linux ARM64 and deployed in private production. Native x86-64 is planned. |
| CI/CD & Delivery | Self-hosted Woodpecker CI, Docker / OCI | Candidate retention and protected-tag promotion verified for the JVM archive and both ARM64 images |
| Production Runtime & Recovery | Digest-pinned containers, external secrets, persistent MongoDB | Private deployment, container recreation, manual encrypted backups, isolated restore and same-release JVM/Native rollback validated; definitive backups and full disaster recovery pending |

Version numbers are declared in the Gradle wrapper, plugins, and Quarkus platform properties; those files remain the source of truth for future forks.

---

## 🏗️ Project Architecture

The backend is a **modular monolith**: each feature owns its HTTP contracts, use cases, domain, and infrastructure adapters.

```text
src/main/kotlin/br/com/brunno/
├── features/
│   ├── auth/
│   │   ├── api/             # Profile-specific login REST resources and DTOs
│   │   ├── cli/             # Isolated one-time first-ADMIN command entrypoint
│   │   ├── application/     # Credential verification, login, rate-limit admission, bootstrap
│   │   ├── domain/          # Credential domain and repository contract
│   │   └── infrastructure/  # BCrypt, MongoDB credentials/rate limiting, RSA/JWT
│   └── users/
│       ├── api/             # ADMIN-protected users and credential provisioning API
│       ├── application/     # Create and lookup use cases; validation errors
│       ├── domain/          # User, UserRole, UserRepository, normalization
│       └── infrastructure/  # MongoDB document, mapper, repository adapter
└── shared/
    ├── health/             # Shared operational endpoints
    ├── http/               # Startup validation of proxy trust and CORS settings
    ├── persistence/        # Automatic versioned MongoDB migrations and lease lock
    └── error/              # HTTP error response and exception mapping

db/
├── migrations/
│   ├── V001__users_email_unique.js
│   ├── V002__user_credentials.js
│   ├── V003__auth_sessions.js
│   ├── V004__auth_sessions_user_index.js
│   └── auth_session_indexes.js
└── tests/
    ├── test_v001.sh
    ├── test_v002.sh
    ├── test_v003.sh
    └── test_v004.sh

src/main/docker/
└── Dockerfile.native-arm64
```

### 📏 Architecture Guidelines

- **API** handles HTTP, DTOs, validation, and mapping; business rules belong elsewhere.
- **Application** orchestrates use cases using explicit contracts.
- **Domain** must not depend on Quarkus, HTTP, persistence, or infrastructure details.
- **Infrastructure** implements technical contracts, including repositories and token services.
- **Shared** contains genuinely cross-cutting code, not unrelated feature business logic.
- Cross-feature interactions should use explicit public contracts rather than importing another feature's internals.

The `users` feature implements application use cases and ADMIN-protected `GET /users/{id}`, `POST /users`, and `PUT /users/{id}/credentials`. The user API is enabled when `app.persistence.mongodb.enabled=true`; regular development defaults do not expose it without that configuration. The isolated HTTP test profile enables the API with an alternative repository, without MongoDB. `POST /auth/login` is a non-functional mock in `dev`/`test` and a separate persisted-credential/JWT resource in `prod`. Other routes include `/status`. Update/delete user endpoints are not implemented.

#### Self-profile and private avatars (AQK-12)

The API identifies the caller from the verified access token’s `sub` claim. The profile routes accept no account ID. Profile responses use `Cache-Control: private, no-store` and `Pragma: no-cache`. Name and avatar updates return the profile as stored by the atomic write. The administrative `/users` routes still require `ADMIN`.

| Request | Result |
| --- | --- |
| `GET /profile/me` | Returns the caller’s profile. The `avatar` field is null when no photo exists. |
| `PUT /profile/me` | Accepts JSON such as `{"name":"Alex"}`. The trimmed name must contain 1–100 characters. |
| `PUT /profile/me/avatar` | Accepts a static PNG in the multipart field `file` and returns the updated profile. |
| `GET /profile/me/avatar` | Returns private image bytes with `Cache-Control: private, no-store`, or 404 if absent. |
| `DELETE /profile/me/avatar` | Clears the reference immediately. Repeated removal returns 204. |

Clients must convert other formats to static PNG before upload. Files may be up to **2 MiB** and **4096 × 4096 pixels**. The default HTTP request limit is 3 MiB including multipart framing. The API checks the file size before loading it, then checks the PNG signature, chunk order and CRCs, dimensions, palette references and compressed scanlines. Animated PNG and the `iCCP`, `iTXt` and `zTXt` chunks are unsupported. Export static PNGs without embedded color profiles or compressed text. Invalid files and malformed `multipart/form-data` bodies return 400 and leave the current photo unchanged without reserving keys or contacting S3. Requests exceeding the HTTP limit may receive 413 before reaching the resource.

Storage is off by default. To enable it, set `APP_STORAGE_S3_ENABLED=true`, supply the endpoint origin, region and bucket from [the environment example](.env.example), and keep path-style access enabled for Garage. Use `avatars/` as the private prefix. Append the mounted secret file to `QUARKUS_CONFIG_LOCATIONS` while preserving existing locations. The file supplies `app.storage.s3.access-key-id` and `app.storage.s3.secret-access-key`. The API checks enabled storage configuration at startup. This check does not establish connectivity or verify bucket permissions. Name edits work with storage disabled. Uploads and reads that require disabled storage return 503. The built-in S3 transport pins `HTTP/1.1` explicitly (`HttpClient.Version.HTTP_1_1`) to avoid cleartext `Upgrade: h2c` handshakes on `http://` endpoints and keep wide compatibility across Garage, MinIO, Ceph RGW, LocalStack, AWS S3 and reverse proxies. Storage failures log only non-sensitive metadata (operation, HTTP status and sanitized S3 error code or I/O exception class) while returning a generic 500 to clients.

Each upload reserves a fresh key in MongoDB before writing to S3. A conditional update activates the key and queues the old key for deletion in the same user document. Concurrent uploads can return 409. An interrupted upload can hold its reservation for five minutes. With storage enabled, a worker runs every minute to recover expired reservations and retry pending deletions. Only retired keys can be deleted. Cleanup requires HTTP 204 or an explicit S3 `NoSuchKey` error on HTTP 404. An unknown 404 or a missing bucket keeps the deletion pending. The worker skips malformed documents and reports counts for processed documents, completed and deferred deletions, and invalid records. A failed physical deletion does not restore access to a removed photo. Storage processing errors return 500 without exposing credentials or object keys.

Downloads require HTTP 200 and `image/png`. The client limits image responses to 2 MiB and control or error responses to 16 KiB during receipt. The API revalidates the PNG and checks its length, media type and dimensions against MongoDB before serving it.

#### Avatar change rate limiting (AQK-22)

In `prod`, `PUT /profile/me/avatar` and `DELETE /profile/me/avatar` share a MongoDB-backed fixed-window rate limiter (`avatar_rate_limit_windows` collection with `WriteConcern.JOURNALED` and a TTL index on `expireAt`), completely isolated from `login_rate_limit_windows`. Admission runs **before** reading the uploaded file bytes, running PNG inspection, or contacting S3.

- **Default quotas (`prod`):** **10 mutations / 15 min (`900 s`)** per authenticated account (`sub`) and **40 mutations / 15 min (`900 s`)** per verified client IP (`remoteAddress().hostAddress()`). Origin is checked first, then account (a rejected per-account attempt still consumes its origin slot, matching login rate limiting).
- **Independent routes:** `GET /profile/me`, `PUT /profile/me`, `GET /profile/me/avatar`, and all `/auth/*` routes do not consume or suffer blocking from this limiter.
- **Failure policy:** Exceeded quotas return **HTTP 429** with `Retry-After` (seconds until window reset), `Cache-Control: private, no-store`, `Pragma: no-cache`, and a generic JSON error body without altering the current photo or creating pending deletions. Limiter/MongoDB unavailability fails closed with a generic **HTTP 500**.
- **HMAC pseudonymization:** Supports an optional dedicated key (`APP_USERS_AVATAR_RATE_LIMIT_HMAC_KEY_BASE64`, plus planned rotation `APP_USERS_AVATAR_RATE_LIMIT_NEXT_HMAC_KEY_BASE64` / `APP_USERS_AVATAR_RATE_LIMIT_HMAC_SWITCH_AT`) and falls back automatically to `APP_AUTH_RATE_LIMIT_HMAC_KEY_BASE64` (and its rotation) using the distinct HMAC domain prefix `avatar-v1`.

| Property | Environment variable | Default / validation |
| --- | --- | --- |
| `app.users.avatar-rate-limit.user.max-attempts` | `APP_USERS_AVATAR_RATE_LIMIT_USER_MAX_ATTEMPTS` | `10`; positive integer. |
| `app.users.avatar-rate-limit.user.window-seconds` | `APP_USERS_AVATAR_RATE_LIMIT_USER_WINDOW_SECONDS` | `900`; range `1–86400`. |
| `app.users.avatar-rate-limit.origin.max-attempts` | `APP_USERS_AVATAR_RATE_LIMIT_ORIGIN_MAX_ATTEMPTS` | `40`; positive integer. |
| `app.users.avatar-rate-limit.origin.window-seconds` | `APP_USERS_AVATAR_RATE_LIMIT_ORIGIN_WINDOW_SECONDS` | `900`; range `1–86400`. |
| `app.users.avatar-rate-limit.hmac-key-base64` | `APP_USERS_AVATAR_RATE_LIMIT_HMAC_KEY_BASE64` | Optional dedicated 32–128 byte Base64 key; falls back to `APP_AUTH_RATE_LIMIT_HMAC_KEY_BASE64`. |
| `app.users.avatar-rate-limit.next-hmac-key-base64` | `APP_USERS_AVATAR_RATE_LIMIT_NEXT_HMAC_KEY_BASE64` | Optional dedicated next key; requires dedicated current key and switch time. |
| `app.users.avatar-rate-limit.hmac-switch-at` | `APP_USERS_AVATAR_RATE_LIMIT_HMAC_SWITCH_AT` | Optional UTC instant `YYYY-MM-DDTHH:mm:ssZ` for dedicated key rotation. |

#### Feature modules, dynamic menu and Home summaries (AQK-28)

The `features.modules` module (`br.com.brunno.features.modules`) manages the app catalog separately from each feature's own transactional collections and endpoints (`V005__feature_modules`):

- **Transversal contracts (`br.com.brunno.shared.features`):**
  - `@RequiresFeature("<featureId>")`: declarative JAX-RS gate enforced by `RequiresFeatureFilter` (always active, emitting `Cache-Control: private, no-store` and `Pragma: no-cache` on success and error) after AQK-26 active-session verification (`401 SESSION_REVOKED`). Disabled/unknown features (or features whose menu group is disabled/missing) return **HTTP 403** (`code: "FEATURE_DISABLED"`); unauthorized callers return **HTTP 403** (`code: "FEATURE_ACCESS_DENIED"`). Persistence or configuration errors fail closed (**HTTP 500**). Note: `user_feature_permissions` are evaluated in real time, whereas `allowedRoles` rely on the JWT `groups` claim (up to the access token TTL).
  - `FeatureSummaryProvider`: optional CDI plug-in implemented by feature modules to supply live menu badges and Home summary widgets, validated at startup (unique, valid `featureId`) and executed with a bounded timeout (`app.features.summary-provider-timeout-ms`, default `2000` ms). When no provider exists for a feature ID, `GET /app/home` falls back to persisted summaries in `feature_summaries`.
- **App endpoints (`@Authenticated`, `Cache-Control: private, no-store`, `Pragma: no-cache`):**
  - `GET /app/menu`: returns enabled groups and permitted features ordered by the server (omitting unauthorized/disabled items and empty groups). Always includes `minAppVersion` (enforced client-side), `badgeCount` (`Int?`) and `badgeTone` (`primary` | `success` | `neutral`). Canonical Design System icon slugs: `tasks`, `calendar`, `inbox`, `folder`, `chart`, `bell`, `clock`, `help` (other safe slugs are accepted for forward compatibility; clients should render a neutral fallback icon for unknown slugs).
  - `GET /app/home`: returns ordered standardized envelopes (`status: "OK"` or `"UNAVAILABLE"`, plus polymorphic `summary`) for active features with `showOnHome=true` and available data. Individual widget failures or invalid provider snapshots isolate as `UNAVAILABLE` without failing sibling cards.
  - `GET /app/home/{featureId}`: refreshes a single Home widget (for isolated retry), guarded by `FEATURE_DISABLED` / `FEATURE_ACCESS_DENIED`, returning `404` when `showOnHome=false` and `200` (`status: "OK"`, `summary: null`) when the feature has no summary data yet.
- **Admin endpoints (`@RolesAllowed("ADMIN")`):** `/admin/feature-groups`, `/admin/features`, `/admin/users/{userId}/features/{featureId}`, and `/admin/features/{featureId}/summaries/{userId}` (rejecting unknown users with `404` and emitting safe audit logs with `actorId`).

#### Global default HTTP rate limiting (AQK-29)

Every current and future JAX-RS route inherits an automatic in-memory fixed-window rate limiter (`GlobalHttpRateLimitFilter` `@PreMatching` in `br.com.brunno.shared.http`, plus `RouteRateLimitOverrideFilter` for optional `@RateLimit` annotations) enabled by default in `prod` (`%prod.app.http.rate-limit.enabled=true`, `false` in `dev`/`test`). Only `OPTIONS`, `GET`/`HEAD /status` and `GET`/`HEAD /q/health*` are excluded. It runs after AQK-26 active-session verification (`401 SESSION_REVOKED`) and before route matching / RBAC / `@RequiresFeature`. Exceeded limits return **HTTP 429** with `Retry-After`, `Cache-Control: private, no-store`, `Pragma: no-cache`, and `ApiErrorResponse` (`code: "RATE_LIMIT_EXCEEDED"`).

- **Default quotas (60 s):** reads (`GET`/`HEAD`) `120` per account (`sub`) / `300` per verified IP; writes (`POST`/`PUT`/`PATCH`/`DELETE`) `40` per account / `100` per verified IP.
- **Additive overrides (`@RateLimit`):** optional class/method annotation evaluated **in addition** to the global default (strictly restrictive; validated by `ARCH008`).
- **Bounded memory (fail-closed):** keys are hashed with a per-process HMAC-SHA256 secret; expired buckets are purged automatically and capacity is capped at `app.http.rate-limit.max-buckets` (`10000`, range `100`–`200000`), returning `429` under saturation. Runs alongside the persisted MongoDB login and avatar rate limiters.

| Property | Environment variable | Default |
| --- | --- | --- |
| `app.http.rate-limit.enabled` | `APP_HTTP_RATE_LIMIT_ENABLED` | `true` (`prod`), `false` (`dev`/`test`) |
| `app.http.rate-limit.read.user.max-requests` / `window-seconds` | `APP_HTTP_RATE_LIMIT_READ_USER_MAX_REQUESTS` / `..._WINDOW_SECONDS` | `120` / `60` |
| `app.http.rate-limit.read.ip.max-requests` / `window-seconds` | `APP_HTTP_RATE_LIMIT_READ_IP_MAX_REQUESTS` / `..._WINDOW_SECONDS` | `300` / `60` |
| `app.http.rate-limit.write.user.max-requests` / `window-seconds` | `APP_HTTP_RATE_LIMIT_WRITE_USER_MAX_REQUESTS` / `..._WINDOW_SECONDS` | `40` / `60` |
| `app.http.rate-limit.write.ip.max-requests` / `window-seconds` | `APP_HTTP_RATE_LIMIT_WRITE_IP_MAX_REQUESTS` / `..._WINDOW_SECONDS` | `100` / `60` |
| `app.http.rate-limit.max-buckets` | `APP_HTTP_RATE_LIMIT_MAX_BUCKETS` | `10000` |

#### Centralized internationalization (AQK-30)

Translation mechanics are completely internal to `api-quarkus`: clients send their current locale via the standard HTTP `Accept-Language` header (e.g. `en`, `pt-BR`, `pt`, open to future BCP 47 tags) and always receive already-translated text, along with `Content-Language` and `Vary: Accept-Language` (enabled in CORS).

- **Single MongoDB dictionary (`i18n_messages` · `V006__i18n_messages`):** canonical keys (`^[a-z0-9]+(\.[a-z0-9_]+){1,7}$`) seeded automatically on `prod` startup from bundled UTF-8 classpath resources (`src/main/resources/i18n/seed_en.properties` and `seed_pt_BR.properties`, embedded in Native Image via `quarkus.native.resources.includes=i18n/*.properties`) without overwriting texts already edited in the database.
- **Edge-only translation & cache:** domain/application layers carry only symbolic keys and optional `{placeholder}` arguments; `RequestLocaleFilter` translates `ApiErrorResponse.detail` (preserving fixed machine `code` and HTTP `title`) and `AppModulesResource` resolves `titleKey`/`descriptionKey`/`homeActionLabelKey` to flat strings at the HTTP boundary. An in-memory snapshot invalidates immediately on `/admin/i18n` writes, refreshes periodically (`app.i18n.cache-refresh-seconds=60`), and falls back to bundled seeds if MongoDB is unavailable.
- **Admin dictionary endpoints (`@RolesAllowed("ADMIN")`):** `GET /admin/i18n`, `GET /admin/i18n/{key}`, `PUT /admin/i18n/{key}`, and `DELETE /admin/i18n/{key}` (`409` for system or referenced keys). Feature groups (`titleKey`, `descriptionKey?`) and features (`titleKey`, `descriptionKey`, `homeActionLabelKey?`) validate referenced keys exist in `i18n_messages` (clean cutover replacing inline text fields from `v1.8.0`).

| Property | Environment variable | Default |
| --- | --- | --- |
| `app.i18n.default-locale` | `APP_I18N_DEFAULT_LOCALE` | `en` |
| `app.i18n.supported-locales` | `APP_I18N_SUPPORTED_LOCALES` | `en,pt-BR` |
| `app.i18n.auto-seed` | `APP_I18N_AUTO_SEED` | `true` (`prod`), `false` (`dev`/`test`) |
| `app.i18n.cache-refresh-enabled` | `APP_I18N_CACHE_REFRESH_ENABLED` | `true` (`prod`), `false` (`dev`/`test`) |
| `app.i18n.cache-refresh-seconds` | `APP_I18N_CACHE_REFRESH_SECONDS` | `60` |

#### Same-Origin Web SPA authentication channel (AQK-31)

For browser-based client-side SPAs running same-origin behind a reverse proxy (for example `https://web.example.com/` forwarding `/api/*` with prefix stripping to `api-quarkus`), the API provides a separate, opt-in conservative **`WEB`** channel (**disabled by default**: `APP_AUTH_WEB_ENABLED=false`) while leaving `/auth/*` (`MOBILE`) untouched and keeping `quarkus.http.cors.access-control-allow-credentials=false`.

- **Model A1 (HttpOnly refresh cookie + in-memory access JWT):** `POST /auth/web/login` (authenticates active `USER` and `ADMIN` accounts; `ADMIN` RBAC remains enforced on `/users*` and `/admin/*`) and `POST /auth/web/refresh` issue the opaque 256-bit refresh token **exclusively** in `Set-Cookie` (`__Secure-aqk_refresh`; `HttpOnly; SameSite=Strict; Secure`; host-only with no `Domain`; never in JSON) and return a short-lived RS256 access JWT (`expiresIn`, default `300 s`) plus `channel`, `idleTimeoutSeconds`, `idleExpiresAt`, and `sessionExpiresAt`.
- **CSRF & channel isolation:** all `/auth/web/*` requests require an exact match in `APP_AUTH_WEB_ALLOWED_ORIGINS` (`Origin` header), `Sec-Fetch-Site: same-origin` (when sent by the browser), and `X-Client-Channel: web` (`403` otherwise, localized via `Accept-Language`, enforced before JSON parsing and validation). `MOBILE` and `WEB` sessions are strictly isolated across `/auth/refresh`, `/auth/web/refresh`, and `/auth/web/logout`. Logout (`204`) accepts a valid `WEB` Bearer token and/or the refresh cookie and always clears the cookie (`Max-Age=0`), as does any `401` on `/auth/web/refresh` or `/auth/web/logout` (when the in-memory access JWT is expired or absent, omit `Authorization` so cookie-only logout completes cleanly).
- **Rate limits & conservative defaults:** `POST /auth/web/login` applies `@RateLimit(10/60 s)` plus the persisted MongoDB login limiter before BCrypt; `refresh` and `logout` apply `@RateLimit(20/60 s)`. Opening a new `WEB` session above `max-active-sessions` (default `3`) evicts the oldest `WEB` session without touching `MOBILE`. Persistence adds `channel` to `auth_sessions` (legacy documents without it map to `MOBILE`) via `V007__auth_sessions_channel` (`ix_auth_sessions_user_channel_status_last_used`). `GET /auth/sessions` includes `channel` and `GET /auth/session` includes `channel`, `idleTimeoutSeconds`, and `idleExpiresAt` additively.
- **Reverse-proxy note:** browsers send `Origin` on same-origin `POST` requests. Behind a TLS-terminating proxy stripping `/api`, configure `APP_AUTH_WEB_COOKIE_PATH=/api/auth/web` and ensure Quarkus recognizes the public origin (via trusted proxy forwarding with `X-Forwarded-Proto: https` and preserved `Host`, or listing the exact origin in `QUARKUS_HTTP_CORS_ORIGINS` while keeping `access-control-allow-credentials=false`).

| Property | Environment variable | Default / validation |
| --- | --- | --- |
| `app.auth.web.enabled` | `APP_AUTH_WEB_ENABLED` | `false` (`404` when disabled) |
| `app.auth.web.allowed-origins` | `APP_AUTH_WEB_ALLOWED_ORIGINS` | Required exact origins when enabled (HTTPS mandatory in `prod`) |
| `app.auth.web.cookie-secure` | `APP_AUTH_WEB_COOKIE_SECURE` | `true` (cannot be `false` in `prod`; switches cookie name to `aqk_refresh` only outside `prod`) |
| `app.auth.web.cookie-path` | `APP_AUTH_WEB_COOKIE_PATH` | `/auth/web` (must end with `/auth/web`, e.g. `/api/auth/web`) |
| `app.auth.web.access-token-ttl-seconds` | `APP_AUTH_WEB_ACCESS_TOKEN_TTL_SECONDS` | `300` (range `60–900`) |
| `app.auth.web.session.idle-ttl-seconds` | `APP_AUTH_WEB_SESSION_IDLE_TTL_SECONDS` | `1800` (range `60–86400`) |
| `app.auth.web.session.absolute-ttl-seconds` | `APP_AUTH_WEB_SESSION_ABSOLUTE_TTL_SECONDS` | `28800` (range `60–604800`, `idle <= absolute`) |
| `app.auth.web.session.max-rotations` | `APP_AUTH_WEB_SESSION_MAX_ROTATIONS` | `500` (range `1–10000`) |
| `app.auth.web.session.max-active-sessions` | `APP_AUTH_WEB_SESSION_MAX_ACTIVE_SESSIONS` | `3` (range `1–20`) |

#### Web Admin Panel management API (AQK-32)

Administrative endpoints supporting the Web Admin Panel remain protected by `@RolesAllowed("ADMIN")`, AQK-26 active-session enforcement (`401 SESSION_REVOKED`), AQK-29 global rate limiting, and `Cache-Control: private, no-store` / `Pragma: no-cache` headers. List endpoints that grow with usage return the standard pagination envelope `{items, page, size, totalItems, totalPages}` (`page >= 0`, `size` in `1–100`; `400` otherwise).

- **Users & credentials (`V008__users_admin_indexes`):**
  - `GET /users` (`?page=0&size=20&q=&role=&enabled=`): paginated list with safe literal search (regex metacharacters escaped).
  - `GET /users/{id}`, `POST /users`, `PUT /users/{id}`, `PUT /users/{id}/status`: return enriched `UserResponse` (`id`, `name`, `email`, `roles`, `enabled`, `hasCredentials`, `createdAt`, `lastLoginAt`).
  - `POST /users` accepts optional `roles` (default `["USER"]`) and optional `initialPassword` (validated strictly before user persistence; `15+` Unicode code points, max `72` UTF-8 bytes; never logged or returned).
  - `PUT /users/{id}` (`name`, `email`, `roles`) forbids removing your own `ADMIN` role or removing `ADMIN` from the last active `ADMIN` (`409`).
  - `PUT /users/{id}/status` (`{"enabled": true|false}`) blocks login/refresh and revokes all active sessions immediately when disabling; forbids disabling yourself or the last active `ADMIN` (`409`).
  - `PUT /users/{id}/password` sets or resets a strong password and immediately revokes all active sessions (`204`); `PUT /users/{id}/credentials` remains available for initial provisioning.
  - Successful logins (`/auth/login` and `/auth/web/login`) record `lastLoginAt`.
- **Admin session management:** `GET /admin/users/{userId}/sessions`, `DELETE /admin/users/{userId}/sessions/{sessionId}` (`204` idempotent, `404` unknown/wrong owner), and `DELETE /admin/users/{userId}/sessions` (`204`, `404` unknown user), emitting audit logs with `actorId`.
- **Modules & i18n enrichment:**
  - `FeatureGroupResponse` adds `featureCount` and translated `title`/`description` previews alongside `titleKey`/`descriptionKey`.
  - `FeatureDefinitionResponse` adds `restrictedUsersCount`, `summariesCount`, and translated `title`/`description`/`homeActionLabel` previews alongside keys.
  - `GET /admin/users/{userId}/features` keeps `featureIds` and adds `permissions` (`featureId`, `grantedAt`, `grantedBy`, `grantedByName`).
  - `GET /admin/features/{featureId}/users` (`?page=0&size=20&q=`) and `GET /admin/features/{featureId}/summaries` (`?page=0&size=20`) are paginated and enriched with `userName`/`userEmail`; `GET /admin/features/{featureId}/summaries/{userId}` includes `userName`/`userEmail`.
  - `GET /admin/i18n` (`?page=0&size=50&prefix=&system=&q=`) is paginated and includes `updatedByName` and `usageCount`; `GET`/`PUT /admin/i18n/{key}` also include `usedBy` (`type: FEATURE_GROUP | FEATURE`, `id`, `field`).
- **System overview:** `GET /admin/system/overview` returns non-sensitive operational flags, `webSessionPolicy`, account/active-admin counts, catalog totals, `i18nKeys`, and `activeSessions` (`total`, `mobile`, `web`) with no secrets, URIs, or fixed client icon catalogs.

**Architecture enforcement is active:** `src/test/kotlin/br/com/brunno/architecture/ArchitectureRulesTest.kt` uses **ArchUnit 1.5.1** with nine JUnit checks (`ARCH000`–`ARCH008`) covering `auth`, `users`, `modules`, `shared` (including `shared.i18n`), mandatory class-level `@RequiresFeature` gates on future business feature resources, and valid `@RateLimit` annotations.

---

## 🧩 Template Configuration & Reuse

This repository is a **starter**, not a backend for a single product. When creating a fork, review:

```text
service name / application name
Gradle group and artifact identity
Kotlin base package
OpenAPI title and version
database name and connection settings
JWT issuer, audience, and key management
allowed origins / trusted proxies
container image and artifact naming
CI secrets and deployment environment
```

The [identity manifest](template/identity.json) records the starter's public defaults.
Run these commands from the repository root with Java 21 and the existing Gradle Wrapper.

```sh
./gradlew -p tools/template-identity validateIdentity
./gradlew -p tools/template-identity run --args="--check"
./gradlew -p tools/template-identity clean spotlessKotlinCheck check
```

On Windows, use `.\gradlew.bat` in place of `./gradlew`. The [Kotlin tool](tools/template-identity/README.md)
has a separate build. Its `check` task includes manifest validation, repository
comparison and the tool's own tests. Use a second manifest for a read-only
[fork preview](tools/template-identity/README.md#preview-a-fork). The preview
returns a nonzero status when changes are needed. In a disposable fork, follow
the [application and recovery instructions](tools/template-identity/README.md#apply-a-fork)
to apply the target and verify the result.
Keep credentials, keys and deployment settings outside the manifest.
Before enabling workflows, [configure CI for the fork](tools/template-identity/README.md#configure-ci-for-the-fork)
so the quality summary reads the fork's own commit statuses.

After applying a fork, check the Gradle project name, group and version against
the manifest. The application JAR under `build/quarkus-app/app/` follows the
project name and version. The launcher remains `build/quarkus-app/quarkus-run.jar`.
`GET /status` returns the configured `quarkus.application.name` in `name` and
`UP` in `status`. Request JSON from `GET /q/openapi` to verify `info.title`
and `info.version`. The API version is independent of the artifact version.

---

## 🔐 Security & Environments

- **Initial credential provisioning:** `PUT /users/{id}/credentials` requires the ADMIN role, accepts a password without returning it, and returns HTTP `204` on success. Invalid passwords return `400`, unauthenticated requests `401`, insufficient roles `403`, missing users `404`, and existing credentials `409`. The operation does not replace an existing password.
- **New passwords** must be nonblank, contain at least **15 Unicode code points** and fit within **72 UTF-8 bytes**. The first-ADMIN CLI and credential provisioning endpoint apply the same rules. Spaces are preserved. Malformed Unicode and oversized inputs are rejected before storage. A rejected password does not consume the first-ADMIN reservation. Existing users can still sign in with previously issued shorter passwords.
- **Credential storage:** Passwords are hashed using BCrypt (cost 12), with rejection of invalid inputs and hashes. Credentials are stored separately in `user_credentials`, indexed by the user UUID as MongoDB `_id`. Password hashes are excluded from the `User` domain and API responses. ADMIN provisioning, first-ADMIN bootstrap, and persisted login have been validated in isolated MongoDB runs and the private reference production deployment; password recovery remains pending.
- **Development and tests:** The ordinary `dev`/`test` configuration avoids an external MongoDB dependency. `users` HTTP tests use `UsersApiTestProfile` to enable the resource and inject an alternative test repository; `@TestSecurity` covers simulated identities, while separate JWT HTTP tests authenticate real signed Bearer tokens.
- **Production:** Inject MongoDB connection settings securely at runtime using `MONGODB_URI` and `MONGODB_DATABASE` (the configured property expressions). Disposable MongoDB 8.0.32 HTTP E2E validation passed. The private reference deployment also validated authenticated MongoDB with a restricted application account, persistent storage, V001/V002, external secrets, HTTPS and restricted backend access. Manual encrypted application-database backups and isolated restores passed; definitive backups and full disaster recovery remain pending. Each fork must validate its own deployment.
- **Mock login:** The `dev`/`test` `/auth/login` uses fixed development credentials and returns a non-functional example token. It is excluded from `prod`, where a distinct `/auth/login` resource authenticates persisted credentials and issues RS256 JWTs. The earlier `prod` HTTP 404 result applies only to the pre-2.13 build. **Never treat the mock as real authentication.**
- **JWT and RBAC** use SmallRye JWT for RS256 signing and verification. Production tokens carry canonical lowercase UUIDs `sub` and `sid`, e-mail `upn`, `groups`, `iss`, `aud`, `iat`, `exp` and a `kid` header. See [production JWT settings](#production-login-and-jwt-key-configuration) and the [cutover and rotation procedure](#jwt-cutover-and-rsa-key-rotation).
- **Remaining security work:** Operational JWT and HMAC rotation and secret lifecycle procedures, password recovery, device management and global revocation, browser-client validation of [CORS settings](#client-ip-and-browser-origins), abuse monitoring and further deployment hardening. Trusted-proxy handling and resistance to caller-supplied forwarding headers were validated in the private reference deployment; validate those controls again for each new topology.
- Secrets must come from environment injection or a secret manager, never source control or logs.

### First ADMIN bootstrap (separate administrative artifact)

The initial administrator is created **only via an interactive command**, never an HTTP endpoint. Its `@QuarkusMain(name = "bootstrap-admin")` entrypoint must be selected **at build time**, separately from the normal `build/quarkus-app/` API. This functionality is not intended as a public registration flow.

**Preconditions:** provision a restricted MongoDB database and verify migrations V001–V003 before first use; verify there is no existing ADMIN or `admin_bootstrap` reservation; arrange maintenance access, backups and externally managed matching RSA keys; restrict the administrative runtime to the MongoDB network, with **no published HTTP ports**. Do not invoke bootstrap on an unfamiliar or previously used database.

Example build on Linux/macOS from the repository root (use equivalent process environment variables on PowerShell):

```bash
QUARKUS_PACKAGE_MAIN_CLASS=bootstrap-admin \
QUARKUS_PACKAGE_OUTPUT_DIRECTORY=bootstrap-admin \
QUARKUS_HTTP_HOST_ENABLED=false \
./gradlew quarkusBuild --rerun-tasks --no-daemon --console=plain
```

The complete fast-jar package is `build/bootstrap-admin/` (including `quarkus-run.jar`, `app/`, `lib/`, and `quarkus/`). Keep it separate from the normal API package at `build/quarkus-app/`. Build-time selection does not replace **runtime** HTTP disablement.

At runtime, supply `QUARKUS_PROFILE=prod`, `QUARKUS_HTTP_HOST_ENABLED=false`, `MONGODB_URI`, `MONGODB_DATABASE`, `JWT_ISSUER`, `JWT_AUDIENCE`, `JWT_PUBLIC_KEY_LOCATION`, and `APP_AUTH_JWT_PRIVATE_KEY_PATH` through a protected environment or secret manager. The matching RSA keys must already be present: `prod` startup validates them. Run with a real system console (for example an interactive, network-restricted container), **not** piped stdin. Do not pass passwords in CLI arguments, shell history, logs, or environment variables. No HTTP ports should be published.

The command displays the database name and an exact `bootstrap <database-name>` confirmation line **without quotation marks**. Only then does it request administrator name, e-mail, password and password confirmation. It returns **0** on success and **2** on cancellation or denial; it prints the created UUID, but no password or token.

For each MongoDB database, `admin_bootstrap` receives a permanent `_id = "initial-admin"` reservation with journal acknowledgement. The command checks for an existing ADMIN, writes the BCrypt credential with journal acknowledgement, and only then persists the ADMIN user document. These writes are separate. A failure can leave the reservation consumed even if the account is incomplete.

**If bootstrap fails or the first ADMIN loses access**, follow the [first-ADMIN recovery procedure](docs/first-admin-recovery.md). Preserve the reservation and the original data. Never rerun bootstrap to reset a password. The API provides no recovery command.

**Validation status:** the default Quarkus API package and separate admin fast-jar were both built, with no directory overlap. An isolated MongoDB 8.0 + Java 21 E2E verified initial ADMIN creation, BCrypt cost 12, second-attempt denial with unchanged documents, real `POST /auth/login` (200), RS256 signature/claims, ADMIN access (200), missing token (401), wrong password (401), and guarded cleanup of the disposable database. The separate administrative artifact was also used in the private `v1.1.0` production deployment: explicit cancellation, initial ADMIN creation, consumed reservation, subsequent persisted ADMIN login and persistence after container recreation were verified. Before use in a new deployment, check the runtime UID/GID and read access to the complete fast-jar and mounted secrets without weakening permissions. Do not rerun bootstrap on an initialized database.

### Production login and JWT key configuration

The `prod` resource accepts `POST /auth/login` with `email` and `password`, reserves rate-limit capacity **before** checking persisted BCrypt credentials or issuing JWTs, and returns `accessToken`, `tokenType` (`Bearer`), `expiresIn` (seconds), `refreshToken`, `refreshTokenExpiresAt`, `sessionExpiresAt` and `user` (`id` as UUID string, `name`, `email`, `roles`). Invalid credentials return **401**, exceeded quotas return **429**, and request validation failures return **400**. No password hash is returned. The `dev`/`test` mock is a separate build-profile resource.

| Runtime setting | Source / behavior |
|---|---|
| `MONGODB_URI` | Required by `%prod.quarkus.mongodb.connection-string` |
| `MONGODB_DATABASE` | MongoDB database name; explicitly set for production (a local default exists) |
| `APP_DB_MIGRATIONS_AUTO_APPLY` | Runs built-in versioned MongoDB migrations (`V001`–`V004`) under an exclusive lock (`schema_migrations_lock`) on `prod` startup before serving traffic; defaults to `true` in `prod` and `false` in `dev`/`test`. Fails closed on any conflict or invalid data. |
| `JWT_PUBLIC_KEY_LOCATION` | Absolute file path or `file:` URI to the active RSA X.509 `BEGIN PUBLIC KEY` PEM |
| `JWT_SECONDARY_PUBLIC_KEY_LOCATION` | Optional absolute path or `file:` URI to a distinct RSA public PEM during rotation |
| `JWT_ISSUER` | Required issuer in `prod`, shared by JWT signing and verification |
| `JWT_AUDIENCE` | Required single audience identifier for this API in `prod`. Use the same value for signing and verification across replicas. |
| `APP_AUTH_JWT_PRIVATE_KEY_PATH` | Quarkus environment mapping for `app.auth.jwt.private-key-path`; absolute path or `file:` URI to an **unencrypted PKCS#8** RSA `BEGIN PRIVATE KEY` PEM |
| `APP_AUTH_JWT_ACCESS_TOKEN_TTL_SECONDS` | Optional mapping for `app.auth.jwt.access-token-ttl-seconds`; defaults to **900**, valid range **1–3600** seconds |
| `APP_AUTH_SESSION_ABSOLUTE_TTL_SECONDS` | Fixed deadline from login, default 2592000 (30 days), range 60–31536000 |
| `APP_AUTH_SESSION_IDLE_TTL_SECONDS` | Sliding window from login or refresh, default 604800 (7 days), range 60–2592000, at most the absolute lifetime |
| `MP_JWT_VERIFY_CLOCK_SKEW` | Verification tolerance in seconds (`mp.jwt.verify.clock.skew`). Defaults to **60**. Set **0** for strict expiration. Negative values prevent production startup. |

Keys must be RSA **2048 bits or stronger** (3072 recommended). Mount the PEM files outside the repository and restrict access to the runtime identity. Both the API and bootstrap CLI validate the active key pair at startup. An invalid or missing required key, mismatched pair, or invalid or duplicate secondary key prevents startup. The secondary public key is for verification only. Keys are loaded once per process.

#### Access token lifecycle

`POST /auth/login` returns a reusable Bearer JWT with a fixed lifetime. Use `POST /auth/refresh` to rotate the single-use refresh token. Confirm identity with `GET /auth/session` and revoke renewal with `POST /auth/logout`. Manage connected devices with `GET /auth/sessions`, `DELETE /auth/sessions/{id}` (including self-revocation, idempotent on retries) and `DELETE /auth/sessions` (optional `?includeCurrent=true` for global logout). Change the authenticated user's password in `prod` with `PUT /auth/password`, which shares the `login_rate_limit_windows` rate-limit buckets with `POST /auth/login`, validates the new password policy before reserving a quota slot, updates the BCrypt hash and revokes all other active sessions. These four routes return `Cache-Control: private, no-store` and `Pragma: no-cache`.

When `app.auth.sessions.enabled=true` (`prod`), `ActiveSessionIdentityAugmentor` validates that the access token's `sid` session is still active in MongoDB (lightweight projection without `usedTokenHashes`, no in-memory cache, fail-closed) before `@RolesAllowed`, multipart parsing and any resource method. Revoked, expired or missing sessions immediately return a standardized `401 Unauthorized` with `WWW-Authenticate: Bearer error="invalid_token"`, `Cache-Control: no-store`, `Pragma: no-cache`, and `"code": "SESSION_REVOKED"` (except `POST /auth/logout` and self-revocation, which remain idempotent `204` after confirming revocation in storage).

In `prod`, the API automatically applies and verifies versioned MongoDB migrations (`V001`–`V004`) at startup under an exclusive distributed lock (`schema_migrations_lock`) before serving traffic (`APP_DB_MIGRATIONS_AUTO_APPLY=true` by default in `prod`, `false` in `dev`/`test`), failing closed on any schema conflict or invalid document. The built-in Kotlin runner shares the same `schema_migrations` collection and version IDs with the offline `db/migrations/V00*.js` scripts (which remain maintained for offline administrative runs, auditing and CI validation). Keep `auth_session_indexes.js` beside V003. Investigate conflicts manually and preserve existing documents. The production build enables `app.auth.sessions.enabled` at build time. Keep it enabled for persisted login. V003 creates the current and used hash indexes and an absolute expiry TTL index; V004 adds the compound `{ userId: 1, status: 1, lastUsedAt: -1 }` index. See the [token lifecycle contract](docs/token-lifecycle.md) for retry, expiry, shared rate-limit, cross-collection write and compatibility rules.

#### JWT cutover and RSA key rotation

**First deployment:** Configure the same issuer and audience on every replica. Drain the old deployment before serving traffic with the new version. Previously issued tokens without `aud` or `kid` immediately return **401** and clients must sign in again. Keep the cutover policy in place during rollback.

Each RS256 token carries a `kid` header equal to the unpadded Base64URL encoding of SHA-256 over the public key's DER SubjectPublicKeyInfo. Only the matching locally configured key is tried. SmallRye checks the signature, issuer, audience and expiration. A missing or unknown key ID, invalid signature, missing or wrong audience, wrong issuer or expired token returns **401**. An authenticated user without the required role receives **403**.

The production verifier accepts only signed RS256 JWTs and the locally configured RSA public keys; it explicitly enables strict verification-key validation. It preserves configured required claims and token-age/lifetime limits. If `smallrye.jwt.token.kid` is explicitly set, it further restricts the accepted key ID; leave it unset for two-key rotation. Certificate thumbprint verification (`smallrye.jwt.verify.certificateThumbprint=true`, the exact property name recognized by SmallRye JWT 4.6.4) is incompatible with these bare public PEM keys and rejects token verification rather than falling back. Generic SmallRye remote key resolution, alternate signing algorithms, JWE decryption, legacy expiration grace and custom subject/group mappings are not supported by this production verifier. Use the documented configuration above.

For subsequent planned rotations, keep issuer and audience stable and restart replicas in stages. Complete each row across the fleet before starting the next.

| Stage | Active pair | Secondary public key | Verification check |
|---|---|---|---|
| Initial | A | Unset | Accept A only |
| Prepare | A | B | Verify both keys before any replica signs with B |
| Switch | B | A | Verify both generations and record the last issuance with A |
| Retire | B | Unset | Reject A and verify B |

Wait before retirement for the longest lifetime issued with A plus the configured clock skew and a rollout safety margin, measured from the last issuance with A. With 60 seconds of skew, allow at least 960 seconds for the default TTL or 3660 seconds for the maximum TTL, plus the margin. If signing reverts to A during a planned transition, keep both public keys available and restart the timer after switching again.

**Compromise:** Immediately remove the compromised key from signing and verification on every replica. Drain any replica that still trusts it. Require a new login for affected clients and exclude the compromised key from rollback configurations.

#### Session recovery for mobile clients

Use `expiresIn` for the JWT timer. Session deadlines use UTC millisecond precision.
`refreshTokenExpiresAt` slides up to the fixed `sessionExpiresAt`, which matches
`GET /auth/session`'s `expiresAt`. Serialize renewal, store both tokens atomically
in Keychain or Keystore-backed secure storage and keep them out of ObjectBox.
After a lost exchange or HTTP 500 during refresh, clear local credentials and
sign in again. Follow the [operation-specific recovery rules](docs/token-lifecycle.md#mobile-client-requirements).

#### Example login response

```json
{
  "accessToken": "<signed-rs256-jwt>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "refreshToken": "<opaque-single-use-value>",
  "refreshTokenExpiresAt": "2027-01-08T12:00:00Z",
  "sessionExpiresAt": "2027-01-31T12:00:00Z",
  "user": {
    "id": "<uuid>",
    "name": "Example User",
    "email": "user@example.com",
    "roles": ["USER"]
  }
}
```

#### Production login errors

For JSON requests to `POST /auth/login`, application errors contain exactly `title`, `status` (an integer) and `detail`. Use the HTTP status to select client behavior.

| HTTP status | `title` | `detail` | When it applies |
|---|---|---|---|
| 400 | Bad Request | Invalid login request | Empty or null body, malformed JSON, incompatible field types or validation failure |
| 401 | Unauthorized | Invalid credentials | Wrong password, unknown account or account without a credential |
| 429 | Too Many Requests | Too many login attempts | Origin or identity quota exceeded. Wait for the positive number of seconds in `Retry-After`. |
| 500 | Internal Server Error | Login processing failed | Login cannot complete, including failures in admission, credential storage or signing |

Login POST responses include `Cache-Control: no-store` and `Pragma: no-cache` to protect bearer tokens from HTTP caching. Content negotiation errors (`406` and `415`) handled by the production login exception mapper retain their HTTP status with a generic body; framework-level rejections before the mapper may use a different response format.

All three credential failures share the same response. The limiter runs before credential checks, so a blocked attempt returns 429 even for a correct password. Only a successful login returns a token. Routing, content negotiation and CORS checks can reject requests before the login handler runs. The development and test mock keeps its separate validation behavior.

The production login handler logs a fixed `Login processing failed` event for unexpected failures. It omits exception messages, stack traces, account data and counter identifiers. Keep request bodies, authorization headers, credentials, hashes, JWTs and key material out of proxy logs, tracing and database diagnostics as well. Review TLS, trusted proxies and secret handling before public deployment.

### Production login rate limiting

The production-only `LoginRateLimitAdmissionService` runs before BCrypt verification and JWT signing. A shared MongoDB collection, `login_rate_limit_windows`, tracks **fixed UTC time windows** with atomic per-bucket `findOneAndUpdate` operations. Origin quota is reserved **first**, then the normalized e-mail identity quota; a rejected identity request still consumes its origin attempt. Requests count regardless of valid/invalid password, and counters are shared between application replicas using the same MongoDB database and HMAC key. This limiter is not active in the `dev`/`test` mock or the separate offline first-ADMIN bootstrap command.

| Production property | Environment variable | Default / constraint |
|---|---|---|
| `app.auth.rate-limit.hmac-key-base64` | `APP_AUTH_RATE_LIMIT_HMAC_KEY_BASE64` | **Required** for production HTTP login; no default. Standard Base64 encoding of **32–128 random bytes**. |
| `app.auth.rate-limit.next-hmac-key-base64` | `APP_AUTH_RATE_LIMIT_NEXT_HMAC_KEY_BASE64` | Optional distinct next HMAC key. Standard Base64 encoding of 32–128 random bytes. Requires a switch time. |
| `app.auth.rate-limit.hmac-switch-at` | `APP_AUTH_RATE_LIMIT_HMAC_SWITCH_AT` | Optional UTC instant in whole seconds, e.g. `2030-03-15T12:01:00Z`. Requires the next key. |
| `app.auth.rate-limit.identity.max-attempts` | `APP_AUTH_RATE_LIMIT_IDENTITY_MAX_ATTEMPTS` | `5`; positive integer. |
| `app.auth.rate-limit.identity.window-seconds` | `APP_AUTH_RATE_LIMIT_IDENTITY_WINDOW_SECONDS` | `300`; range `1–86400`. |
| `app.auth.rate-limit.origin.max-attempts` | `APP_AUTH_RATE_LIMIT_ORIGIN_MAX_ATTEMPTS` | `30`; positive integer. |
| `app.auth.rate-limit.origin.window-seconds` | `APP_AUTH_RATE_LIMIT_ORIGIN_WINDOW_SECONDS` | `60`; range `1–86400`. |

Use a dedicated HMAC secret independent of the JWT keys. Provision it through a secret manager or protected runtime environment. Keep key material out of source control, command arguments, examples and logs. With only the current key configured, the same key applies to every window. Missing current keys, invalid keys, equivalent keys, invalid switch times and incomplete rotation settings prevent login when the limiter is resolved. The offline bootstrap CLI does not resolve this limiter.

MongoDB stores only pseudonymous `_id` keys (`v1:<dimension>:<bucket>:<HMAC-SHA256>`), attempt counts and `expireAt`; it does not persist the raw e-mail or IP in the counter identifiers. The TTL index on `expireAt` (`expireAfterSeconds: 0`) permits asynchronous MongoDB cleanup after each fixed window ends; **TTL deletion is not immediate or a guarantee of exact deletion at the boundary**. An over-quota request receives a generic JSON **HTTP 429** response with a positive, numeric `Retry-After` header (seconds remaining in that window); it does not receive a JWT. MongoDB/index/unknown write failures propagate and prevent an unthrottled successful login rather than silently admitting the request.

#### Scheduled HMAC rotation

Each login uses the same UTC time for both quotas. Each dimension selects its key by the **start of its fixed window**. Windows starting before the switch keep key A through expiration. Windows starting at or after the switch use B. Each dimension still increments one counter per reservation, with the same document format, expiration and `Retry-After` calculation. No migration or counter copying is required.

For example, with the default quotas and a 12:01:00 UTC switch, the origin window starting at 12:01 uses B immediately. The identity window that began at 12:00 keeps A until 12:05. An identity that already exhausted its quota stays blocked for the remainder of those five minutes.

1. Keep A as the current key. Choose a future switch time that allows the entire rollout to finish. Distribute B and the same UTC switch time to every replica. Keep clocks synchronized, quota sizes and window lengths unchanged, and the same MongoDB database throughout.
2. Restart replicas before the switch and verify the configuration on every instance. Include replacement and autoscaled instances. Drain stale replicas. If the rollout cannot finish in time, cancel the schedule everywhere before the switch or suspend login until the fleet is consistent.
3. After the switch, retain A and the schedule for at least the longer of the two window durations (300 seconds by default), plus a margin for clock differences and in-flight requests. A restart during this period must keep both keys and the original time.
4. Promote B to the current key and remove both optional settings together on each replica. Restart the fleet and retire A. Rollbacks must preserve the active schedule or the promoted key. Reverting to A alone can split counters.

**Emergency replacement.** Directly replacing a key changes the counter identifiers and can grant fresh attempts inside an existing window. If A is compromised, suspend login, remove A everywhere and provision B consistently. Keep login paused until all previous windows have expired, allowing for clock differences and outstanding requests. Resume only with B.

### Client IP and browser origins

The login quota uses the IP exposed by Vert.x through `remoteAddress().hostAddress()`. Quarkus handles [proxy trust](https://quarkus.io/guides/http-reference/#running-behind-a-reverse-proxy) and [CORS](https://quarkus.io/guides/security-cors/). The browser's `Origin` header never supplies the rate-limit key.

| Setting | Default in all profiles | Deployment rule |
|---|---|---|
| `QUARKUS_HTTP_PROXY_PROXY_ADDRESS_FORWARDING` | `false` | Enable only when a controlled proxy sanitizes forwarded headers. |
| `QUARKUS_HTTP_PROXY_TRUSTED_PROXIES` | Unset | With forwarding enabled, specify the immediate proxy IPs or restricted CIDRs as a comma-separated list. Missing trust, hostnames and /0 networks fail startup. |
| `QUARKUS_HTTP_CORS_ORIGINS` | Unset, same origin only | Use comma-separated exact origins. Packaged production requires HTTPS. Development and tests also accept HTTP, for example `http://localhost:5173`. |

**Proxy setup.** Direct connections and untrusted peers use the connection IP even if a client sends forwarding headers. Only a trusted peer can supply the client address through `X-Forwarded-For`. The standard `Forwarded` header is ignored. Without a forwarded client IP, clients behind that proxy share its quota.

1. Limit access to the backend and trust only addresses actually observed at its socket. Avoid shared container or client networks. Use the same settings on every replica.
2. At the last trusted hop, strip inbound `Forwarded` and `X-Forwarded-*` values. Write a single verified client IP to `X-Forwarded-For`. Never append to a caller-supplied chain. Preserve the public Host and set any required scheme and port metadata from trusted connection information. Forwarded host and prefix overrides and the PROXY protocol are disabled.
3. Verify through the deployed proxy that two clients have independent quotas and that varying client-supplied headers cannot reset a blocked quota. Review shared quotas for clients behind NAT.

**Browser access.** Use scheme, host and optional port without paths, trailing slashes, wildcards, regular expressions or credentials. The filter accepts same-origin requests and clients without an `Origin` header. Unlisted cross-origin requests and preflights receive **403**. Allowed preflights advertise `GET`, `POST`, `PUT`, `DELETE`, `Authorization` and `Content-Type`. Browser clients can send a Bearer token and read `Retry-After` on **429**. Credentialed CORS is disabled. Protected routes still require authentication and the appropriate roles.

#### Historical login and rate-limit validation

**Operational validation (2026-11-16):** isolated Java 21 + MongoDB 8.0 Docker runs, no published ports, validated incorrect/unknown credentials (`401`), identity and shared-origin quotas (`429`), `Retry-After`, forwarded-header spoofing resistance, correct persisted ADMIN login (`200`), BCrypt, JWT RS256 signature/claims, protected endpoint RBAC, HMAC counter shape and TTL index. Both dedicated test databases were removed only after ownership checks, explicit confirmation and verified cleanup. These are **laboratory E2E checks**, not a production deployment or a load/availability assessment. The positive run reused the previously validated **phase 2.14 bootstrap CLI** and the current **phase 2.15 API JVM artifact**; it does not constitute a fresh bootstrap CLI build validation with the phase 2.15 code.

---

## 🚀 Running Locally

### Prerequisites

- **JDK 21** for compilation and execution (the Gradle wrapper selects a compatible toolchain).
- No local Docker or MongoDB installation is needed for the current **database-independent development and test flows**.

### 💻 Development (Live Reload)

Linux / macOS:

```bash
./gradlew quarkusDev
```

Windows / PowerShell:

```powershell
.\gradlew.bat quarkusDev
```

Endpoints to verify:

```text
GET  http://localhost:8080/status
GET  http://localhost:8080/q/health
     http://localhost:8080/q/swagger-ui
POST http://localhost:8080/auth/login   (dev/test mock; prod persisted credentials + RS256 JWT)
```

`quarkusDev` runs continuously, so the Gradle task remains active until stopped.

---

## 🧪 Testing & Quality

### Unit Tests

JUnit 5 tests cover the `LoginUseCase` directly, without HTTP, CDI, Docker, or a database:

- Valid credentials and authenticated user data.
- E-mail normalization.
- Invalid password and unknown e-mail rejection.

```bash
./gradlew test
```

```powershell
.\gradlew.bat clean check --console=plain
```

**Validated original baseline: 4 unit tests passing.** Additional tests cover persisted credential verification, redaction, login orchestration, RS256 token issuance, external-key loading, REST response mapping and rate-limit contracts/settings/admission/HMAC/mapping. The **phase 2.14 database-independent `clean check` passed 150/150 tests**. The expanded **phase 2.15 `clean check` and `quarkusBuild` passed on 2026-11-16**; that console run did not report a per-test count. **AQK-16 (2026-11-24):** `clean spotlessKotlinCheck check` passed locally and the restored PR passed all required Woodpecker checks, including ArchUnit and JaCoCo verification; no new current test count is claimed here.

### API & Integration Tests

`@QuarkusTest` and REST Assured exercise the mock-login HTTP contract, including successful login, invalid credentials (401), invalid e-mail (400), and blank password (400). The administrative `users` API adds **11 HTTP scenarios** covering `GET /users/{id}` and `POST /users`: 200/201 success, 401 unauthenticated, 403 unauthorized, 404 missing user, 400 invalid input, and 409 duplicate e-mail. These use an alternative test repository and do not connect to MongoDB.

The HTTP boundary tests use direct, trusted and untrusted peers. They check the address selected by Vert.x, same-origin and native requests, exact origin matching, preflight responses and the exposed retry header. The peer probe exists only in test sources. Run these tests without MongoDB using `./gradlew test --tests '*HttpBoundaryTest' --tests '*HttpSecurityPolicyTest'`. Deployment checks through a real proxy remain separate from these tests; the private reference deployment validated trusted-proxy address handling and forged-header resistance. Browser-client CORS integration remains pending.

A separate **5-test RS256 JWT HTTP suite** (`UserResourceJwtTest`) sends actual signed Bearer tokens through the Quarkus verifier and RBAC layer, without `@TestSecurity`: ADMIN accepted (200), USER forbidden (403), wrong issuer (401), altered signature (401), and expired token (401). These tests use generated keys. The later `prod` startup smoke tests validate real external key loading, fail-closed startup, and the production login route; a separate MongoDB E2E run validates the real persisted USER login.

```powershell
.\gradlew.bat test --tests "*UserResourceJwtTest" --console=plain
```

**Validated original baseline: 4 HTTP tests passing; 8/8 baseline overall.** These are historical milestones. The phase 2.14 standard suite contained **150 tests**. The phase 2.15 standard suite includes new rate-limit unit/profile/mapper tests; `test` / `check` still exclude tagged MongoDB integration tests and require no local Docker or database.

### Production HTTP end-to-end smoke test (separate from JUnit)

An isolated **MongoDB 8.0.32 + Java 21 JVM** run validated the production resource with a temporary database named `api_quarkus_it_auth_*`, matching generated RSA PEM files and network-local HTTP. It checked ADMIN-authorized user creation and initial credential provisioning (201/204), duplicate provisioning (409), persisted USER login (200), RS256 signature and claims, USER rejection on an ADMIN route (403), ADMIN acceptance (200), missing token (401), wrong password / unknown user (401), and invalid e-mail (400).

In the earlier phase 2.13 E2E, the ADMIN Bearer token used for setup was generated by the test, not obtained through an ADMIN credential login. The later phase 2.14 bootstrap E2E independently verified **persisted ADMIN login** and ADMIN JWT authorization with a disposable MongoDB database. In phase 2.15, separate negative and positive private-network E2E runs validated production MongoDB rate limiting, `401`/`429`, `Retry-After`, real ADMIN JWT/RBAC and guarded disposable database cleanup. These runs are **not** part of Gradle's default `check` task and do not certify managed key rotation or a public deployment. Test databases and temporary keys were cleaned up as applicable.

### Private production acceptance (initial `v1.1.0` baseline)

The private reference deployment reused the official Native ARM64 image without rebuilding. The following operational checks were performed separately from CI and the disposable laboratories:

| Scenario | Result |
|---|---|
| HTTPS, `/status`, health, liveness and readiness | PASS |
| First ADMIN bootstrap and persisted ADMIN login | PASS |
| RS256 JWT issuance and authenticated access | PASS |
| ADMIN user creation, lookup, duplicate rejection and initial credential provisioning | PASS |
| Persisted USER login and ADMIN-only RBAC | PASS |
| Identity/origin quotas, `429` / `Retry-After`, TTL index and forged-header resistance | PASS |
| Independent application and database container recreation with persistent data | PASS |
| Manual encrypted application-database backups and isolated restore | PASS |
| Same-release JVM fallback and rollback to Native, with runtime-specific secret ownership | PASS |
| Temporary validation user/credential removal and final authenticated lookup (`404` for removed user) | PASS |

These results establish the tested private deployment's operational acceptance, not a certification of all forks, a public deployment, load capacity, full disaster recovery, production key rotation or rollback across releases. Definitive backups of the final state, full disaster recovery, reboot verification and external alert-delivery testing remain outstanding. No new CI run or release build was required for this deployment.

### MongoDB Integration Tests

The tagged `MongoLoginAttemptRateLimiterIntegrationTest` suite covers fixed-window quotas, concurrency, shared counters, TTL and error paths. Run it separately from the default `clean check` and HTTP E2E tests.

The first-ADMIN suites include **nine integration tests** covering reservation, partial writes, authentication and [offline recovery](docs/first-admin-recovery.md#disposable-rehearsal). The credential repository adds four tests for creation, UUID lookup, BCrypt hash preservation and duplicate-key rejection (`11000`). The user repository adds five tests. Migration `V002__user_credentials.js` and its destructive test harness `db/tests/test_v002.sh` were validated against MongoDB 8.0.32 using isolated disposable databases.

Run `mongoIntegrationTest` only on an **isolated, disposable MongoDB instance**.
The repository suites use `MONGODB_DATABASE`. Bootstrap and rate-limit suites create and drop
their own databases on the same server. The `api_quarkus_it_` prefix alone cannot isolate a shared server.
The following example assumes a fresh MongoDB 8.0 instance on loopback and `mongosh` on the host.

```bash
export MONGODB_URI='mongodb://localhost:27017'
export MONGODB_DATABASE='api_quarkus_it_users'
mongosh --norc --nodb --quiet --file db/migrations/V001__users_email_unique.js &&
  mongosh --norc --nodb --quiet --file db/migrations/V002__user_credentials.js &&
  mongosh --norc --nodb --quiet --file db/migrations/V003__auth_sessions.js &&
  mongosh --norc --nodb --quiet --file db/migrations/V004__auth_sessions_user_index.js &&
  bash ./gradlew mongoIntegrationTest --no-build-cache --console=plain
```

With the same isolated server and migrations, run
`bash ./gradlew clean check sessionCombinedCoverage` for additional coverage evidence.
The conventional gate still uses only `build/jacoco-quarkus.exec` with thresholds of
75% lines and 68% branches. Integration writes `build/jacoco-mongo.exec` and
`build/jacoco-mongo/`. The optional report merges both data sets by class and probe
in `build/reports/jacoco/sessionCombinedCoverage/`. Run both suites from one revision
in the same workspace. Separate Woodpecker jobs keep their independent gates.

User e-mails are normalized (trim + `Locale.ROOT` lowercase). The migration `db/migrations/V001__users_email_unique.js` creates a unique `ux_users_email` index on the `users` collection and records its application in `schema_migrations`. The migration and its explicit destructive-test harness (`db/tests/test_v001.sh`) were validated with idempotency and negative cases. **Never run the destructive test harness on production data.**

The [MongoDB workflow](.woodpecker/integration-mongodb.yml) targets pull requests to
`main` and pushes to `main` after the build runner wakes up. It uses a separate service
per workflow, with no host port, shared data directory or publishing credentials.
Forks must provision the referenced Linux AMD64 images on their Docker runner and
provide an isolated workflow network. The service stores data in its container layer.
Woodpecker owns service teardown, including on failure and cancellation.

The preparation step checks readiness, the pipeline-specific data path and the absence
of application databases before applying all sequential versioned migrations (`V001`–`V004+`) twice. The Java 21 step runs
the integration task from a clean build and validates fresh JUnit XML. The baseline
is seven suites and 52 tests, including 17 session repository tests and 8 automatic migration runner tests. Each suite must meet its own minimum with no failures,
errors or skips. Update the suite inventory and fixtures together when coverage changes.
Run `bash scripts/ci/aqk8_mongodb_selftest.sh` to check input guards and synthetic XML
without a database. The integration workflow runs separately from `check` and HTTP E2E.
Its result is required by `quality-summary`.

### Coverage & Quality Gates

The [summary workflow](.woodpecker/quality-summary.yml) waits for nine
workflows and runs on both success and failure. It reads the latest Gitea status
for each input on the same commit and event. Missing or pending statuses are
retried for a bounded time. Only nine successes produce a passing summary.
The summary itself is the tenth context. Verify all ten PR contexts on the fork
before requiring them individually in branch protection.

| Workflow | Responsibility |
|---|---|
| `security-wake-x86` | Build-runner availability prerequisite for the self-hosted CI. |
| `quality-detekt` | **Spotless 8.10.4 / ktlint 1.8.0** formatting, **Detekt** static analysis, and **PMD CPD 7.29.0** Kotlin duplication gate for the API; Spotless and Detekt for the identity tool. |
| `quality-tests` | Database-independent JUnit / Quarkus tests, including seven **ArchUnit 1.5.1** architecture checks (`ARCH000`–`ARCH006`); identity tool JUnit tests and manifest validation/consistency checks. |
| `quality-coverage` | Independent test execution and **JaCoCo** verification: **LINE ≥75%** and **BRANCH ≥68%**. |
| `security-gitleaks` | Secret detection, including repository-history inspection and reviewed existing findings policy. |
| `security-opengrep` | Blocking Kotlin SAST with exact tracked-file coverage of the API and identity tool main/test sources. |
| `security-trivy` | Separate locked Gradle runtime vulnerability scans for the API and identity tool; both must pass the existing HIGH/CRITICAL blocking policy. |
| `integration-mongodb` | Disposable MongoDB, migration checks and integration test reports. |
| `build-jvm` | Fork identity, Java 21 fast-jar build, archive verification and SHA-256. Pushes to `main` also run disposable `http-e2e-prod`. Protected `v*` tags additionally build/test both ARM64 images and publish the release directly. |
| `quality-summary` | Requires **9/9** successful inputs. A passing run reports `CHECKS=9`, `PASSED=9`, `FAILED_OR_NOT_SUCCESSFUL=0` and `AQK_5_CONSOLIDATED_GATE=PASS`. |

Run `python3 -B scripts/ci/test_aqk8_summary.py` from the repository root to check
the dependency list, event isolation, retries and failure handling offline.

#### Local quality commands

Run the complete database-independent checks (including Detekt, ArchUnit, JaCoCo verification, and PMD CPD):

```bash
./gradlew clean spotlessKotlinCheck check --console=plain
```

```powershell
.\gradlew.bat clean spotlessKotlinCheck check --console=plain
```

Additional targeted commands (Linux/macOS; on Windows replace `./gradlew` with `.\gradlew.bat`):

```bash
./gradlew spotlessKotlinCheck detekt --console=plain   # formatting + Detekt
./gradlew aqk16CpdKotlin --console=plain                # PMD CPD only
./gradlew test --tests '*ArchitectureRulesTest' --console=plain
./gradlew jacocoTestCoverageVerification --console=plain
bash scripts/quality_quarkus.sh all                    # CI-style summary on bash
bash scripts/quality_quarkus.sh detekt                 # existing static-quality workflow
```

`check` depends on `aqk16CpdKotlin` and runs the repository's verification tasks, but it does **not** execute the dedicated MongoDB integration suites, private-network HTTP E2E smoke tests, or Native Image builds. The external Gitleaks/OpenGrep/Trivy gates are separate Woodpecker workflows, not Gradle `check` tasks.

#### Kotlin duplication policy

PMD CPD analyzes every `*.kt` under `src/main/kotlin`, using **60 consecutive tokens**, without ignoring identifier or literal differences. The Gradle task checks that the XML report covers the expected production Kotlin files, fails on lexical/analysis errors, and fails if any duplication group is reported. The validated restored baseline scanned **73 files**, found **0 duplication groups**, and reported **0 analysis errors**. The report is written to `build/reports/aqk16-cpd/cpd-60.xml`; CPD XML can contain source fragments, so do not publish it indiscriminately.

#### Validation and regression policy

```text
measure → review findings → fix real issues → establish baseline
        → validate positive and negative paths → block regressions
```

The AQK-16 regression cycle demonstrated **PASS → FAIL → PASS** for formatting/architecture/duplication enforcement. Specifically, the PMD negative commit `e496f93` introduced two temporary production Kotlin fixtures: Spotless and Detekt passed, CPD detected one duplication group and failed `quality-detekt`, and `quality-summary` failed as required. The extra classes also affected the coverage gate during this controlled test. Commit `223eccc` reverted both fixtures; **all seven independent workflows and the consolidated check returned to `SUCCESS`**. A failing test commit is retained only in Git history, not in the restored source tree.

Security scanning is a gate, not a substitute for production secret management, runtime hardening, deployments, or the dedicated MongoDB integration suites.

---

## 🧱 Native Image and Linux ARM64

Native Image is a **required delivery path for Linux ARM64**, not an optional experiment. Building on an AMD64 host does not automatically produce an ARM64 executable: the target architecture requires an ARM64-compatible Mandrel/GraalVM compiler. The validated workflow used an ARM64 Mandrel **25** container under QEMU/binfmt on an AMD64 build host, with Gradle/Kotlin preparation on **JDK 21 AMD64**. Runtime hosts do **not** install Java, Gradle, or Mandrel.

### A. Generate native-image inputs with Java 21

Use a separate clean checkout of the same revision for native preparation.
Keep the verified JVM candidate, its extraction and the HTTP evidence in
the original workspace. Both Gradle builds write to `build/`.

```bash
builder=quay.io/quarkus/ubi9-quarkus-mandrel-builder-image:jdk-25@sha256:321e89a847d419f671c2ccab0ec572262ef48858cfb72174f18d2e0bc01e1a20
./gradlew quarkusBuild \
  -Dquarkus.profile=prod \
  -Dquarkus.package.jar.enabled=false \
  -Dquarkus.native.enabled=true \
  -Dquarkus.native.sources-only=true \
  -Dquarkus.native.container-build=true \
  -Dquarkus.native.builder-image="$builder" \
  --console=plain
```

This prepares `build/native-sources/`, including `native-image.args`, the intermediate JAR, dependencies, and compiler metadata. The native-only invocation disables additional JAR packaging; normal JVM development and tests remain available.

### B. Compile for Linux ARM64 using Mandrel 25

In the same shell, use a working `linux/arm64` QEMU/binfmt handler or an ARM64 build host.
Check that the generated builder reference matches the pinned image before compiling.

```bash
test "$(cat build/native-sources/native-builder.image)" = "$builder" || exit 1

docker run --rm --platform linux/arm64 \
  --cpus=4 --memory=6g --memory-swap=7g \
  --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -v "$PWD/build/native-sources:/work" -w /work \
  --entrypoint /bin/bash \
  "$builder" \
  -lc 'native-image $(cat native-image.args) -J-Xmx4g --parallelism=2'
```

The invocation above was validated for this project's generated arguments. Scripts that must handle paths containing spaces should parse the generated argument file robustly. Verify the ELF architecture with `readelf -h <runner-binary>` (`Machine: AArch64`).

**Historical reference:** An early ARM64 build under emulation took **25 min 32 s** to compile and reported **3.22 GB peak compiler RSS**. Build time and memory usage vary with the application and host.

### C. Package and run the JVM-free ARM64 image

`src/main/docker/Dockerfile.native-arm64` uses `quay.io/quarkus/ubi9-quarkus-micro-image:2.0`, which does **not** require a JDK or JRE to run the native executable.

```bash
# From the repository root after the Native Image build:
docker buildx build \
  --platform linux/arm64 --load \
  -f src/main/docker/Dockerfile.native-arm64 \
  -t api-quarkus:native-arm64 \
  build/native-sources

docker image inspect api-quarkus:native-arm64 \
  --format 'OS={{.Os}} ARCH={{.Architecture}}'
```

The initial smoke test verified that the packaged executable matched the compiled binary by SHA-256 and that `/status` and `/q/health` returned `UP` with an isolated MongoDB 8.0 instance. The release checks below also cover authentication and database connectivity recovery.

### D. Prepare the JVM image and check a running candidate

In the original workspace, use the clean, verified fast-jar from the same
revision. [Dockerfile.jvm](src/main/docker/Dockerfile.jvm) targets Java 21 and
copies the launcher, dependency inventory and all three application directories.
Both runtime Dockerfiles pin multi-platform base images. Select ARM64 explicitly.

```bash
image=$(python3 -c 'import json; print(json.load(open("template/identity.json"))["imageName"])')
docker buildx build --platform linux/arm64 --load \
  -f src/main/docker/Dockerfile.jvm -t "$image:jvm-arm64" .
docker image inspect "$image:jvm-arm64" --format 'OS={{.Os}} ARCH={{.Architecture}}'
```

`build-jvm` compiles the separate smoke tests on PRs and main pushes. To run
them against either candidate, start that image in an isolated network with
the production settings, ephemeral keys and a disposable MongoDB instance.
Run the following from the JVM workspace with its existing Quarkus build
metadata. Set the test host and port to the candidate reachable from the
test runner, without publishing a public port.

```bash
QUARKUS_HTTP_TEST_HOST=127.0.0.1 QUARKUS_HTTP_TEST_PORT=18080 \
  QUARKUS_DEVSERVICES_ENABLED=false QUARKUS_MONGODB_DEVSERVICES_ENABLED=false \
  ./gradlew testNative -x quarkusBuild --rerun --tests '*StatusResourceIT'
```

The external host selects the running target. Skipping `quarkusBuild` avoids a
second compilation. Require three successful cases in `build/test-results/testNative/`
for service identity, health and readiness with MongoDB. Verify the running
image digest and architecture separately. The HTTP checks alone cannot
identify which runtime served the requests.

**Planned native x86-64:** A dedicated **Linux x86-64 (`linux/amd64`) Native Image build and runtime target** is part of the longer-term release roadmap. It has **not been implemented or tested**; compiler selection, build validation, and image publication will be addressed in the final project phases, without changing the currently validated ARM64 path.

### E. ARM64 validation (initial `v1.1.0` baseline)

All three [StatusResourceIT](src/native-test/kotlin/br/com/brunno/shared/health/StatusResourceIT.kt) cases passed against the running Native candidate under QEMU. They checked `/status`, `/q/health` and `/q/health/ready` without recompiling the executable.

On physical ARM64, both images ran by digest with a disposable MongoDB instance. The tests covered persisted login, JWT verification, role-based access, rate limiting and RSA key rotation. During a separate connectivity test, login returned a generic HTTP 500 with no token while MongoDB was unreachable. Readiness and authenticated login recovered after reconnection without restarting either process.

The single-node recovery test used `directConnection=true` and `serverSelectionTimeoutMS=3000`. The first JVM run exceeded the probe's 40-second HTTP timeout. Adding `socketTimeoutMS=5000` to the test URI allowed both variants to complete the scenario. The template still takes its production connection string from `MONGODB_URI`. Choose timeouts for your topology and workload. Reassess direct connections before using a replica set.

Private production deployment by digest and the implemented user creation, lookup, initial credential provisioning, persisted login and RBAC flows were subsequently validated on Native in AQK-10. The JVM fallback and return to Native were also validated. Controlled load testing, public deployment (if required), and coverage for future user-management features remain separate from this acceptance.

---

## ⚙️ CI/CD & Containerization

Woodpecker publishes nine individual results and `quality-summary` to Gitea.
The reference project requires all ten checks before a merge.

```text
Gitea pull request
       │
       ▼
Woodpecker (self-hosted build infrastructure)
       ├── security-wake-x86
       ├── quality-detekt   (Spotless + Detekt + PMD CPD)
       ├── quality-tests    (JUnit / Quarkus + ArchUnit)
       ├── quality-coverage (JaCoCo)
       ├── security-gitleaks
       ├── security-opengrep
       ├── security-trivy
       ├── integration-mongodb
       ├── build-jvm (JVM fast-jar on PR; + HTTP E2E on main push; + ARM64 OCI & release on v* tag)
       └── quality-summary  (requires 9/9 SUCCESS)
       │
       ▼
Gitea required checks / merge review
```

Only the installed [administrative worker](docs/oci-runner.md) on protected `v*` tags receives the Docker socket. PRs and pushes to `main` receive no Docker socket and no publication credentials. Review workflow changes before execution. The worker builds and tests the two images sequentially without publication credentials. The publisher runs separately without Docker access and prints the ready-to-paste Portainer `image:` reference after verifying all three published deliverables.

### JVM build candidates

[build-jvm](.woodpecker/build-jvm.yml) runs on pull requests to `main`, pushes
to `main`, and protected `v*` release tags. It checks the fork identity, builds
the API with Java 21 and validates the fast-jar using Python's standard library.
Only the installed publisher handles release publication on tags. Keep
the complete `quarkus-app/` tree together when moving or extracting the archive.

To produce a local candidate, run these commands from the checkout with Git,
Java 21, Bash and Python 3.11 or newer. The clean build removes prior outputs.

```bash
bash ./gradlew -p tools/template-identity checkIdentity
bash ./gradlew clean quarkusBuild --no-build-cache -Dquarkus.profile=prod -Dquarkus.package.jar.type=fast-jar
python3 -B scripts/ci/test_aqk8_jvm.py
python3 -B scripts/ci/aqk8_jvm.py --local
(cd build/artifacts && sha256sum -c *.sha256)
```

The packager writes three files to a fresh `build/artifacts/` directory.

| File | Contents |
| --- | --- |
| `<serviceName>-<projectVersion>-jvm.tar.gz` | Validated application, launcher, dependencies and Quarkus runtime files under `quarkus-app/` |
| `<archive>.sha256` | SHA-256 and the archive's base name |
| `<serviceName>-<projectVersion>-jvm.json` | Schema version, service, project version, artifact type (`jvm-fast-jar`), file name, archive and inventory digests, Git SHA, event, pipeline number, retry count and working tree state |

CI requires the checked-out commit to match the pipeline SHA and the working tree
to be clean. Local builds record `event=local`, a null pipeline number and the
actual working tree state. Neither form attests to an HTTP test or a release.
The verifier checks the dependency inventory, the launcher's boot classpath and
the Quarkus application index. It rejects unexpected files and the administrative
entrypoint, then extracts the archive into a new temporary directory and compares
each file with the original. Review these checks when upgrading Quarkus or adding
application resources. Keep credentials, local configuration and reports outside
the distribution. Never package the separate `build/bootstrap-admin/` output.

### Production HTTP E2E on main

Pushes to `main` and protected `v*` tags run the HTTP test in [build-jvm](.woodpecker/build-jvm.yml).
The packager keeps its verified extraction in `build/e2e-app/` for those events.
The Java 21 step starts that copy in the `prod` profile on container loopback.
It checks the archive digest and the manifest against the project identity, Git
revision, pipeline number and retry count before setup and again before recording success.
It compares the complete extraction inventory with both the original build tree
and the manifest before launch and before reporting success. The packager and
HTTP step log the archive and inventory digests; the publisher independently
recomputes the inventory from the archive before any upload. Both login tokens
must be absent from the child log, even without a prefix.
Pull requests compile both HTTP harnesses and exercise the packaging,
publication and OCI lab checks offline.

Use an isolated workflow network and workspace. The MongoDB service belongs to
this workflow only. It has no published port, persistent data mount or shared
database. Both migration passes and a pipeline-specific server path check must
succeed before the harness seeds two synthetic accounts with BCrypt cost 12.
The seed is specific to this disposable test. Use the interactive CLI for real
first-ADMIN provisioning. The test never invokes that CLI or adds an HTTP route.

The [HTTP harness](scripts/ci/AqkHttpE2e.java) uses Java 21 and libraries already
in the fast-jar. It creates an ephemeral RSA key pair and an independent HMAC
key. Keys and application logs stay in the test container's temporary directory.
The checks cover readiness with MongoDB, service identity, persisted login,
RS256 signature and claims, ADMIN access, USER denial, unauthenticated access,
login errors, cache headers and rate limiting with `Retry-After`.

An unsuccessful test fails `build-jvm` and therefore `quality-summary`. A successful
run writes `build/e2e-result.json` alongside the artifacts directory, with the
candidate metadata and `httpE2e` set to `passed`. This file is workspace evidence.
On protected `v*` tags, the subsequent OCI build and release publisher consume
these exact verified outputs and publish them directly when configured.
For a failed run, use the reported phase to diagnose the problem and retry in a
fresh workspace with a new disposable service. Never print the child process log.

### ARM64 image E2E in a disposable lab

The [OCI runner](scripts/ci/aqk9_oci_e2e.py) tests one local image at a time.
Use a trusted Linux Docker host with ARM64 execution support, Python 3.11+,
`findmnt`, tmpfs at `/dev/shm` and a local Docker Unix socket. Keep Docker
access and registry credentials out of PR containers. The lab needs the
MongoDB 8 image pinned in the runner and `eclipse-temurin:21-jdk` locally.
It pulls no images. Review the scripts, fast-jar inventory and image IDs on
the host before running any code with Docker access.

Use the verified fast-jar from the same revision for the probe's dependencies.
Set `NATIVE_IMAGE_ID` and `JVM_IMAGE_ID` to the complete local `sha256:` IDs
from `docker image inspect`. Run from the repository root.

```bash
python3 -B scripts/ci/test_aqk9_oci_e2e.py
python3 -I -B scripts/ci/aqk9_oci_e2e.py native "$NATIVE_IMAGE_ID" build/quarkus-app
python3 -I -B scripts/ci/aqk9_oci_e2e.py jvm "$JVM_IMAGE_ID" build/quarkus-app
```

If Docker requires sudo, validate it interactively with `sudo -v` in the
same terminal and append `--sudo` to each lab command. The runner uses
`sudo -n` for Docker only. Keep the session active through cleanup.

Each run creates an internal network and an empty MongoDB instance, checks
the target, applies both migrations twice and seeds synthetic accounts.
The [probe](scripts/ci/AqkOciE2e.java) shares loopback with the API.
No ports are published. Ephemeral keys stay in tmpfs. The checks cover
startup rejection, login and RBAC, counter HMACs and TTL index settings,
RSA rotation, missing HMAC configuration and loss of MongoDB. The final
test intentionally stops the lab database. Expect `AQK9_CLEANUP_PASS`
and the matching `AQK9_PASS` marker. On interruption, inspect only resources
with the lab's unique `aqk9.e2e` label. Preserve sanitized evidence and
verify ownership before removing leftovers.

Protected `v*` tags run these checks sequentially on the build host. Record
the platform, image ID, source revision and test results for each variant.
Verify the registry manifest digest after automatic publication. Physical ARM64
acceptance remains available on demand (for example after Mandrel, base image or
major Quarkus upgrades) using prebuilt probes outside the build host.

### JVM package and ARM64 image promotion

The [JVM package guide](docs/jvm-publication.md) and [ARM64 publication guide](docs/oci-publication.md) describe how to configure a fork and recover from an interrupted publication.

| Event | Delivery workflow |
| --- | --- |
| Pull request to `main` | Build and verify the JVM archive, compile the Native smoke tests and run offline publication checks without Docker socket or registry credentials. |
| Push to protected `main` | Run all ten gates including disposable `http-e2e-prod` on the extracted fast-jar. No Native/OCI build, Docker socket, candidate retention or registry credentials. |
| Protected version tag | Verify the protected `main` tip, 10/10 push checks, tag policy and dynamic version floor; build and test the JVM archive and both ARM64 images in E2E/QEMU; publish all three deliverables directly, print the Portainer `image:` reference, create idempotent Gitea/GitHub releases (with tag-only GitHub mirror and redacted private hostname) and send Gotify `started`/`finished`/`failed` notifications. |

For example, for `v1.2.3`, the stable package version and both OCI tags are `1.2.3`. Verify each delivery independently. Publication is not atomic across the three artifacts. Deployment is a separate manual operation.

For offline publication checks, run `python3 -B scripts/ci/test_aqk8_release.py` and `python3 -B scripts/ci/test_aqk9_release.py` from the repository root.

### Production deployment and runtime operations

The reference deployment runs the latest published Native ARM64 image by digest (`v1.5.0` at the time of writing; `v1.1.0` established the initial AQK-10 baseline) and retains the JVM image as an alternative runtime. The following practices apply to each independent fork; no specific hosting provider or secret manager is required.

1. Verify the approved release, image manifest digest and target architecture. Deploy the exact retained image by digest; do not rebuild it for deployment. Keep publication and deployment approvals separate.
2. Provision authenticated, persistent MongoDB storage and a least-privilege application account. On `prod` startup, the API automatically verifies and applies pending versioned migrations (`V001`–`V004`) under an exclusive lease lock (`schema_migrations_lock`) before serving traffic (`APP_DB_MIGRATIONS_AUTO_APPLY=true`). Use the separate first-ADMIN CLI only on a verified uninitialized database.
3. Supply runtime settings and key material through protected external secrets. Verify the effective UID/GID and file permissions of each image. The validated release uses UID 1001 for Native and UID 185 for JVM; adapt private secret ownership when changing runtimes rather than modifying the images or broadening access. Recheck these identities on future releases.
4. Use TLS, restricted backend access, explicitly trusted proxies and safe logging. Validate health/readiness and authenticated endpoints from the intended client network; configure external monitoring and verify alert delivery independently.
5. Protect backups with encryption, retention and independent copies. Rehearse restores in isolated environments. An application-database restore alone does not restore database accounts, runtime secrets or the entire deployment; maintain a complete disaster-recovery procedure.
6. Before an update, retain the complete service specification, current image digest and secret references, and verify backup and migration compatibility. Validate convergence, health, authentication and persistence after deployment. Roll back only to a compatible configuration and data schema, preserving the required keys and secrets.

The tested Native-to-JVM and JVM-to-Native switch used the same release and preserved the database. It does not establish downgrade compatibility across releases or zero-downtime operation. Definitive backup/restore coverage and full disaster recovery remain separate operational work.

---

## 📐 Project Guidelines

- Keep feature boundaries explicit and verify them through tests or static analysis.
- Prefer constructor injection and domain-independent interfaces.
- Keep business logic testable without an HTTP server or database.
- Never ship development credentials, fake authentication, or debug exceptions to production.
- Avoid artificial test coverage, unnecessary abstractions, and broad lint suppressions.
- Keep product identity and environment configuration centralized for forks.
- Separate build-time operations from lightweight runtime deployment.

---

## 📚 Related Projects

- [`Brunno13/api-bun`](https://github.com/Brunno13/api-bun) — Bun / Elysia backend and architectural reference.
- [`Brunno13/app-kmp`](https://github.com/Brunno13/app-kmp) — Kotlin Multiplatform reusable base app.
- [`Brunno13/app-react-native`](https://github.com/Brunno13/app-react-native) — React Native / Expo reusable base app.
- [`Brunno13/app-flutter`](https://github.com/Brunno13/app-flutter) — Flutter reusable base app.

---

When adapting this starter, configure the [fork identity](template/identity.json), supply environment-specific keys and database settings, and verify the [release prerequisites](docs/oci-publication.md) on your own infrastructure.

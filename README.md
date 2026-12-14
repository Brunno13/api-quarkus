# ⚡ API Quarkus (Kotlin) 

Reusable **Kotlin + Quarkus REST API starter** for mobile and web backends. Designed to be forked into independent production projects, with a feature-first modular monolith, clear architecture boundaries, environment-based configuration, and an incremental quality and security strategy.

> **Current stage (December 2026):** Foundation validated on **Gradle 9.8.1**, **Quarkus 3.40.1 LTS**, **Kotlin 2.4.10**, and **Java 21**. The ADMIN-protected users API, BCrypt (cost 12), MongoDB repositories, migrations V001/V002, and one-time first-ADMIN bootstrap are implemented. Production `POST /auth/login` verifies persisted credentials, issues RS256 Bearer tokens, and now enforces **MongoDB-backed fixed-window rate limiting** by normalized identity and network origin (`429` with `Retry-After`); the `dev`/`test` mock remains separate. The phase 2.14 baseline passed **150 standard tests** and **seven dedicated MongoDB bootstrap integration tests**. On **2026-11-16**, the phase 2.15 `clean check` and `quarkusBuild` passed, as did separate private-network HTTP E2E tests for login, JWT/RBAC, `401`/`429`, HMAC/TTL counters and audited deletion of both disposable databases. The latest rate-limit MongoDB JUnit integration suite is separate from the default `check`. Both ARM64 variants passed isolated HTTP authentication tests under QEMU. Registry and physical ARM64 validation are pending. Automated key provisioning and rotation, recovery/refresh/revocation, and production deployment remain pending.
>
> **AQK-8 CI update:** Woodpecker reports nine individual workflows and a consolidated result on pull requests to `main` and pushes to `main`. The [quality summary](#coverage--quality-gates) now includes disposable MongoDB integration tests and JVM candidate verification. Branch protection is configured separately in Gitea.

---

## 🚀 Key Features

- **Credential Persistence and Provisioning:** BCrypt (cost 12), isolated `UserCredential` domain, MongoDB repository and migrations, ADMIN-only initial provisioning, and verified credential-based production login.
- **First ADMIN Bootstrap:** One-time interactive Quarkus command-mode entrypoint (not an HTTP route), with exclusive MongoDB reservation, fail-closed writes, and separate JVM packaging.
- **Reusable Backend Foundation:** Start a new API from a fork without coupling business code to a specific product or hosting environment.
- **Modular Architecture:** Feature-first organization with pragmatic Clean Architecture (`api`, `application`, `domain`, `infrastructure`).
- **REST & API Documentation:** Quarkus REST, Jackson, Bean Validation, OpenAPI / Swagger UI.
- **Dependency Injection:** CDI / Arc with constructor-based dependencies.
- **Persistence Foundation:** MongoDB Panache Kotlin, domain repository contracts, normalized e-mail addresses, and explicit versioned index migrations.
- **User Administration API:** `GET /users/{id}` and `POST /users` with `ADMIN` authorization, use-case isolation, input validation, and HTTP 200/201/400/401/403/404/409 contracts.
- **Development Bootstrap:** Local Quarkus dev mode and current unit/API tests run without requiring Docker or a database.
- **Authentication** uses a mock in `dev`/`test` and persisted MongoDB + BCrypt login in `prod`. Production issues bounded RS256 JWTs with an issuer, audience and key ID, supports staged RSA key rotation and enforces RBAC.
- **Production Login Rate Limiting:** Shared MongoDB fixed-window quotas per normalized e-mail and network origin, HMAC-SHA256 pseudonymous keys, TTL cleanup, fail-closed admission and generic HTTP `429` / `Retry-After`.
- **Enforced PR Quality & Security:** Self-hosted Woodpecker required checks for Spotless/ktlint, Detekt, ArchUnit architecture tests, JaCoCo line/branch coverage, PMD CPD Kotlin duplication, Gitleaks secret scanning, OpenGrep SAST, Trivy, and a fail-closed consolidated status. Standard `check` remains database-independent.
- **Portable Delivery:** Validated Native Image for `linux/arm64` in a JVM-free OCI runtime. The joint publisher requires installation and operational validation. Deployment and native `linux/amd64` builds remain planned.

---

## 🗺️ Project Roadmap

### ✅ Completed (validated checkpoints)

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

- [ ] Automate JWT key provisioning and rotation per environment and validate deployed secrets management. The API supports staged rotation using externally mounted keys.
- [ ] Implement self-service credential recovery. For first-ADMIN incidents, follow the [offline recovery procedure](docs/first-admin-recovery.md).
- [ ] Establish secure production MongoDB configuration and extend persistence coverage as new use cases require it (including update/delete if added).
- [ ] Validate repository CRUD through the deployed Native Image and on the physical ARM64 target.
- [ ] Maintain and periodically review the enforced PR quality/security baselines, thresholds, scanner versions, and exception policies as the starter grows; add focused regression tests when a gate changes.
- [ ] Complete refresh-token rotation, revocation/logout, session controls, abuse monitoring and additional negative security tests.
- [ ] Validate secret distribution, clock synchronization and trusted-proxy client IP handling in the intended deployment topology. The limiter supports scheduled HMAC rotation per window.
- [ ] Validate push retention and protected-tag promotion of both ARM64 images on installed Woodpecker workers.
- [ ] Harden readiness, logging, observability, and production configuration.
- [ ] Add native **Linux x86-64 (`linux/amd64`)** build and runtime validation in the final delivery phases; ARM64 remains the currently validated native target.

---

## 🛠️ Tech Stack

| Area | Technology | Status |
|---|---|---|
| Language & Build | **Kotlin 2.4.10**, **Gradle 9.8.1**, **Java 21 bytecode** | Validated |
| Framework & DI | **Quarkus 3.40.1 LTS**, REST, Jackson, CDI / Arc | Validated |
| Validation & Docs | Hibernate Validator, SmallRye OpenAPI / Swagger | Configured |
| Database | **MongoDB 8.0 + Panache Kotlin (Repository pattern)** | Adapter implemented; migration V001 and isolated integration validated |
| Authentication | Profile-scoped mock, persisted login, first-ADMIN CLI, BCrypt, SmallRye JWT Verify / Build, RBAC | RS256 issuance and external-key startup checks validated; one-time ADMIN bootstrap and persisted ADMIN login E2E PASS; staged RSA rotation supported, automation pending |
| Login protection | MongoDB fixed-window rate limiting, atomic counters, TTL, HMAC-SHA256, HTTP 429 | Production HTTP negative/positive E2E PASS in isolated MongoDB; scheduled HMAC rotation supported, deployment review pending |
| Observability | SmallRye Health, JSON logging | Basic setup; hardening pending |
| Testing | JUnit 5, Quarkus Test, REST Assured, test-security, ArchUnit 1.5.1, JaCoCo | AQK-16 database-independent `clean check` PASS with architecture and coverage verification; dedicated MongoDB suites remain separate. Historical phase 2.14: **150/150** standard tests and **7/7** bootstrap MongoDB tests PASS |
| Quality & Security | Spotless 8.10.4 / ktlint 1.8.0, Detekt, ArchUnit, PMD CPD 7.29.0, JaCoCo, Gitleaks, OpenGrep, Trivy | Enforced in existing Woodpecker PR checks; eight required contexts PASS at `223eccc` |
| Native Image | Mandrel / GraalVM 25; Quarkus UBI9 Micro | Linux ARM64 build and JVM-free container tested; native x86-64 planned |
| CI/CD & Delivery | Self-hosted Woodpecker CI, Docker / OCI | PR quality/security and consolidated checks operational; ARM64 Dockerfile validated; JVM candidate retention and protected-tag promotion configured; OCI image publication and deployment automation pending |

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
    └── error/              # HTTP error response and exception mapping

db/
├── migrations/
│   ├── V001__users_email_unique.js
│   └── V002__user_credentials.js
└── tests/
    ├── test_v001.sh
    └── test_v002.sh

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

**Architecture enforcement is active:** `src/test/kotlin/br/com/brunno/architecture/ArchitectureRulesTest.kt` uses **ArchUnit 1.5.1** with seven JUnit checks (`ARCH000`–`ARCH006`) run by `test` / `check` and therefore by Woodpecker `quality-tests` and `quality-coverage`. These cover required package presence, inward-only domain/application dependencies, isolation from frameworks and persistence, and feature/shared boundaries. Deliberate exceptions preserve the current `auth` → `users.domain` / selected `users.application` contracts and shared exception mappers, without allowing adapter leakage. A controlled domain-framework dependency was rejected by `ARCH002` during CI regression testing; the negative fixture was reverted.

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
- **Credential storage:** Passwords are hashed using BCrypt (cost 12), with rejection of invalid inputs and hashes. Credentials are stored separately in `user_credentials`, indexed by the user UUID as MongoDB `_id`. Password hashes are excluded from the `User` domain and API responses. ADMIN provisioning, first-ADMIN bootstrap, and production login have been validated in isolated MongoDB runs; password recovery remains pending.
- **Development and tests:** The ordinary `dev`/`test` configuration avoids an external MongoDB dependency. `users` HTTP tests use `UsersApiTestProfile` to enable the resource and inject an alternative test repository; `@TestSecurity` covers simulated identities, while separate JWT HTTP tests authenticate real signed Bearer tokens.
- **Production:** Inject MongoDB connection settings securely at runtime using `MONGODB_URI` and `MONGODB_DATABASE` (the configured property expressions). Disposable MongoDB 8.0.32 HTTP E2E validation passed; real deployment, network restrictions, backup, and secret provisioning have not been validated.
- **Mock login:** The `dev`/`test` `/auth/login` uses fixed development credentials and returns a non-functional example token. It is excluded from `prod`, where a distinct `/auth/login` resource authenticates persisted credentials and issues RS256 JWTs. The earlier `prod` HTTP 404 result applies only to the pre-2.13 build. **Never treat the mock as real authentication.**
- **JWT and RBAC** use SmallRye JWT for RS256 signing and verification. Production tokens carry UUID `sub`, e-mail `upn`, `groups`, `iss`, `aud`, `iat`, `exp` and a `kid` header. See [production JWT settings](#production-login-and-jwt-key-configuration) and the [cutover and rotation procedure](#jwt-cutover-and-rsa-key-rotation).
- **Remaining security work:** Automated JWT and HMAC secret distribution, password recovery, refresh/revocation, session handling, deployment verification of [proxy and CORS settings](#client-ip-and-browser-origins), abuse monitoring, and production deployment hardening.
- Secrets must come from environment injection or a secret manager, never source control or logs.

### First ADMIN bootstrap (separate administrative artifact)

The initial administrator is created **only via an interactive command**, never an HTTP endpoint. Its `@QuarkusMain(name = "bootstrap-admin")` entrypoint must be selected **at build time**, separately from the normal `build/quarkus-app/` API. This functionality is not intended as a public registration flow.

**Preconditions:** provision a restricted MongoDB database and verify migrations V001/V002 before first use; verify there is no existing ADMIN or `admin_bootstrap` reservation; arrange maintenance access, backups and externally managed matching RSA keys; restrict the administrative runtime to the MongoDB network, with **no published HTTP ports**. Do not invoke bootstrap on an unfamiliar or previously used database.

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

**Validation status:** the default Quarkus API package and separate admin fast-jar were both built, with no directory overlap. An isolated MongoDB 8.0 + Java 21 E2E verified initial ADMIN creation, BCrypt cost 12, second-attempt denial with unchanged documents, real `POST /auth/login` (200), RS256 signature/claims, ADMIN access (200), missing token (401), wrong password (401), and guarded cleanup of the disposable database. The administrative command has **not** been deployed to a real production environment; operational controls and production rollout require separate review.

### Production login and JWT key configuration

The `prod` resource accepts `POST /auth/login` with `email` and `password`, reserves rate-limit capacity **before** checking persisted BCrypt credentials or issuing JWTs, and returns `accessToken`, `tokenType` (`Bearer`), `expiresIn` (seconds), and `user` (`id` as UUID string, `name`, `email`, `roles`). Invalid credentials return **401**, exceeded quotas return **429**, and request validation failures return **400**. No password hash is returned. The `dev`/`test` mock is a separate build-profile resource.

| Runtime setting | Source / behavior |
|---|---|
| `MONGODB_URI` | Required by `%prod.quarkus.mongodb.connection-string` |
| `MONGODB_DATABASE` | MongoDB database name; explicitly set for production (a local default exists) |
| `JWT_PUBLIC_KEY_LOCATION` | Absolute file path or `file:` URI to the active RSA X.509 `BEGIN PUBLIC KEY` PEM |
| `JWT_SECONDARY_PUBLIC_KEY_LOCATION` | Optional absolute path or `file:` URI to a distinct RSA public PEM during rotation |
| `JWT_ISSUER` | Required issuer in `prod`, shared by JWT signing and verification |
| `JWT_AUDIENCE` | Required single audience identifier for this API in `prod`. Use the same value for signing and verification across replicas. |
| `APP_AUTH_JWT_PRIVATE_KEY_PATH` | Quarkus environment mapping for `app.auth.jwt.private-key-path`; absolute path or `file:` URI to an **unencrypted PKCS#8** RSA `BEGIN PRIVATE KEY` PEM |
| `APP_AUTH_JWT_ACCESS_TOKEN_TTL_SECONDS` | Optional mapping for `app.auth.jwt.access-token-ttl-seconds`; defaults to **900**, valid range **1–3600** seconds |
| `MP_JWT_VERIFY_CLOCK_SKEW` | Verification tolerance in seconds (`mp.jwt.verify.clock.skew`). Defaults to **60**. Set **0** for strict expiration. Negative values prevent production startup. |

Keys must be RSA **2048 bits or stronger** (3072 recommended). Mount the PEM files outside the repository and restrict access to the runtime identity. Both the API and bootstrap CLI validate the active key pair at startup. An invalid or missing required key, mismatched pair, or invalid or duplicate secondary key prevents startup. The secondary public key is for verification only. Keys are loaded once per process.

#### Access token lifecycle

`POST /auth/login` returns a reusable Bearer JWT with a fixed lifetime. Only a new login can issue another access token today. Clear the local token on logout. A new login, password reset, role change or shorter issuance lifetime leaves the original JWT and its embedded roles intact. A copied token may still work until expiration plus verifier tolerance, provided its key, issuer and audience remain trusted.

Read the [token lifecycle contract](docs/token-lifecycle.md) for client behavior, incident handling and the planned single-use refresh and session revocation rules. The current API has no refresh, logout or session-management endpoints.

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

#### Example login response

```json
{
  "accessToken": "<signed-rs256-jwt>",
  "tokenType": "Bearer",
  "expiresIn": 900,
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

**Browser access.** Use scheme, host and optional port without paths, trailing slashes, wildcards, regular expressions or credentials. The filter accepts same-origin requests and clients without an `Origin` header. Unlisted cross-origin requests and preflights receive **403**. Allowed preflights advertise `GET`, `POST`, `PUT`, `Authorization` and `Content-Type`. Browser clients can send a Bearer token and read `Retry-After` on **429**. Credentialed CORS is disabled. Protected routes still require authentication and the appropriate roles.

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

The HTTP boundary tests use direct, trusted and untrusted peers. They check the address selected by Vert.x, same-origin and native requests, exact origin matching, preflight responses and the exposed retry header. The peer probe exists only in test sources. Run these tests without MongoDB using `./gradlew test --tests '*HttpBoundaryTest' --tests '*HttpSecurityPolicyTest'`. Deployment checks through the real proxy remain separate.

A separate **5-test RS256 JWT HTTP suite** (`UserResourceJwtTest`) sends actual signed Bearer tokens through the Quarkus verifier and RBAC layer, without `@TestSecurity`: ADMIN accepted (200), USER forbidden (403), wrong issuer (401), altered signature (401), and expired token (401). These tests use generated keys. The later `prod` startup smoke tests validate real external key loading, fail-closed startup, and the production login route; a separate MongoDB E2E run validates the real persisted USER login.

```powershell
.\gradlew.bat test --tests "*UserResourceJwtTest" --console=plain
```

**Validated original baseline: 4 HTTP tests passing; 8/8 baseline overall.** These are historical milestones. The phase 2.14 standard suite contained **150 tests**. The phase 2.15 standard suite includes new rate-limit unit/profile/mapper tests; `test` / `check` still exclude tagged MongoDB integration tests and require no local Docker or database.

### Production HTTP end-to-end smoke test (separate from JUnit)

An isolated **MongoDB 8.0.32 + Java 21 JVM** run validated the production resource with a temporary database named `api_quarkus_it_auth_*`, matching generated RSA PEM files and network-local HTTP. It checked ADMIN-authorized user creation and initial credential provisioning (201/204), duplicate provisioning (409), persisted USER login (200), RS256 signature and claims, USER rejection on an ADMIN route (403), ADMIN acceptance (200), missing token (401), wrong password / unknown user (401), and invalid e-mail (400).

In the earlier phase 2.13 E2E, the ADMIN Bearer token used for setup was generated by the test, not obtained through an ADMIN credential login. The later phase 2.14 bootstrap E2E independently verified **persisted ADMIN login** and ADMIN JWT authorization with a disposable MongoDB database. In phase 2.15, separate negative and positive private-network E2E runs validated production MongoDB rate limiting, `401`/`429`, `Retry-After`, real ADMIN JWT/RBAC and guarded disposable database cleanup. These runs are **not** part of Gradle's default `check` task and do not certify managed key rotation or a public deployment. Test databases and temporary keys were cleaned up as applicable.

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
  bash ./gradlew mongoIntegrationTest --no-build-cache --console=plain
```

User e-mails are normalized (trim + `Locale.ROOT` lowercase). The migration `db/migrations/V001__users_email_unique.js` creates a unique `ux_users_email` index on the `users` collection and records its application in `schema_migrations`. The migration and its explicit destructive-test harness (`db/tests/test_v001.sh`) were validated with idempotency and negative cases. **Never run the destructive test harness on production data.**

The [MongoDB workflow](.woodpecker/integration-mongodb.yml) targets pull requests to
`main` and pushes to `main` after the build runner wakes up. It uses a separate service
per workflow, with no host port, shared data directory or publishing credentials.
Forks must provision the referenced Linux AMD64 images on their Docker runner and
provide an isolated workflow network. The service stores data in its container layer.
Woodpecker owns service teardown, including on failure and cancellation.

The preparation step checks readiness, the pipeline-specific data path and the absence
of application databases before applying V001 and V002 twice. The Java 21 step runs
the integration task from a clean build and validates fresh JUnit XML. The baseline
is five suites and 27 tests. Each suite must meet its own minimum with no failures,
errors or skips. Update the suite inventory and fixtures together when coverage changes.
Run `bash scripts/ci/aqk8_mongodb_selftest.sh` to check input guards and synthetic XML
without a database. The integration workflow runs separately from `check` and HTTP E2E.
Its result is required by `quality-summary`.

### Coverage & Quality Gates

**AQK-8:** The [summary workflow](.woodpecker/quality-summary.yml) waits for nine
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
| `build-jvm` | Fork identity, Java 21 fast-jar build, archive verification and SHA-256. Pushes to `main` also require JVM and ARM64 image E2E and candidate retention. |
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
  --cpus=4 --memory=5g --memory-swap=6g \
  --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -v "$PWD/build/native-sources:/work" -w /work \
  --entrypoint /bin/bash \
  "$builder" \
  -lc 'native-image $(cat native-image.args) -J-Xmx3g --parallelism=2'
```

The invocation above was validated for this project's generated arguments. Scripts that must handle paths containing spaces should parse the generated argument file robustly. Verify the ELF architecture with `readelf -h <runner-binary>` (`Machine: AArch64`).

**Reference measurement:** Native Image compilation took **25 min 32 s** under ARM64 emulation (approximately 25 min 50 s end-to-end), with **3.22 GB peak RSS** reported by Mandrel. This is not a guaranteed build time or memory requirement for future releases.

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

The packaged ARM64 image started in a minimal UBI Micro container and returned `UP` from `GET /status` and `GET /q/health`, including synchronous and reactive MongoDB checks against an isolated MongoDB 8.0 instance. The packaged executable matched the original binary by SHA-256. These are **runtime smoke tests**, not full native CRUD tests or a production-host validation.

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

**Pending for ARM64:** native CRUD behavior, execution on physical ARM64 hardware, load tests, registry and release workflow validation, and production deployment.

---

## ⚙️ CI/CD & Containerization

Woodpecker publishes the nine individual results and `quality-summary` to Gitea.
Keep the summary required while validating the two new individual checks.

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
       ├── build-jvm (includes HTTP E2E and OCI retention on main pushes)
       └── quality-summary  (requires 9/9 SUCCESS)
       │
       ▼
Gitea required checks / merge review
```

The [ARM64 publication guide](docs/oci-publication.md) covers candidate digests and physical acceptance. On main pushes, the [administrative worker](docs/oci-runner.md) uses the existing runner's Docker socket. Review workflow changes before execution. The publisher runs separately without Docker access. Both variants passed isolated HTTP tests under QEMU. The joint workflow still needs operational validation. Physical acceptance uses prebuilt images and requires separate authorization. Deployment is a separate operation.

### JVM build candidates

[build-jvm](.woodpecker/build-jvm.yml) runs on pull requests to `main` and pushes
to `main`. It checks the fork identity, builds the API with Java 21 and validates
the fast-jar using Python's standard library. Only the installed publisher handles retention and promotion. Keep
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

Only a push to `main` runs the HTTP test in [build-jvm](.woodpecker/build-jvm.yml).
The packager keeps its verified extraction in `build/e2e-app/` for that event.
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
The retention step uploads the tested archive, checksum and HTTP evidence on
protected main pushes when the publisher installation is configured. Before
promoting a candidate, verify the trusted push
results and the digest of the exact tested archive. A rebuilt archive may differ.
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

The main push runs these checks sequentially on the build host. Record
the platform, image ID, source revision and test results for each variant.
Verify the registry manifest digest and physical ARM64 execution separately.
This lab runner compiles its own probe. Keep it on the build host and use
prebuilt probes on the physical acceptance host.

### JVM package and ARM64 image promotion

The [publication guide](docs/jvm-publication.md) covers candidate
retention, protected release tags, exact producer verification and recovery.
Pull requests run offline policy tests with no package credentials. Candidate
retention requires an administrator-installed publisher and package-writing
secret. Protected release tags promote the exact retained JVM bytes, without
recompilation, after verifying the producer, tag policy and physical approval. Joint
publication requires operational validation. See the guide for the current
administrative-trust model, its limits and fork configuration.
Run `python3 -B scripts/ci/test_aqk8_release.py` from the repository root.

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

This repository is a reusable backend foundation. The users REST API, persisted production login, external-key RS256 issuance/verification, and **phase 2.15 MongoDB-backed login rate limiting** passed the latest database-independent build gates and private HTTP E2E checks. The phase 2.14 baseline of **150 standard tests** remains historical; tagged MongoDB JUnit integration tests are separate. The **AQK-16 required PR quality/security gates** (Spotless, Detekt, ArchUnit, PMD CPD, JaCoCo, Gitleaks, OpenGrep, Trivy, and consolidated status) passed at `223eccc` after controlled negative testing and restoration. Current ARM64 images passed authentication and rate-limit tests under emulation. Physical acceptance, joint release validation, native x86-64 delivery and deployment remain pending.

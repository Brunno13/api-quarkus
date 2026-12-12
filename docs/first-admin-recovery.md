# First ADMIN recovery

Use this procedure when the first administrator loses access or the one-time
bootstrap stops unexpectedly. Keep the original database and its reservation
intact. The API has no password reset endpoint or recovery command. The steps
below require an authorized operator with separate database access.

## 1. Contain and inspect

1. Stop concurrent bootstrap attempts and pause application writes on every
   replica. Confirm the environment and database with the service owner. Record
   the incident, time, build and operator. Keep sensitive evidence private.
2. Take a consistent, protected backup of the database, including indexes and
   migration records. Verify that it restores into an isolated environment.
   Rehearse the selected recovery path there before touching live data.
3. Inspect the following facts with read-only access. Record counts and outcomes
   only. Keep passwords, hashes, tokens and connection strings out of logs,
   tickets, shell history and command arguments.
   - Check for `admin_bootstrap._id = "initial-admin"` and state `consumed`.
   - Count users whose `roles` contains `ADMIN`. Verify the intended user's
     canonical UUID against independent provisioning records.
   - Match `users._id` to `user_credentials._id` by exact UUID string. Check for
     unmatched credentials without displaying their hashes.

The CLI reserves the database, checks for an existing ADMIN, writes the
credential and finally inserts the user. Each write can succeed even if the
caller never receives the acknowledgement. The reservation stores a timestamp
and state but **no user UUID**. Neither timestamps nor a lone orphan credential
prove who owns it.

## 2. Choose the recovery path

| Observed state | Action |
|---|---|
| No reservation, no ADMIN, no orphan credential | Confirm a new installation and a failure before reservation. Only then follow the first-ADMIN bootstrap instructions in the [README](../README.md). |
| Consumed reservation, no ADMIN, no credential for the attempted account | Treat as an interrupted bootstrap. Follow the partial-write procedure below. |
| Consumed reservation, no ADMIN, orphan credential | Preserve the orphan as evidence. Follow the partial-write procedure. Never attach it to a guessed identity. |
| Consumed reservation, verified ADMIN and matching credential | The user write may have succeeded. Check service health, login throttling and authentication configuration. If access is lost, follow the existing-account procedure. |
| Missing or inconsistent reservation with an existing ADMIN, missing credential, unexpected roles, multiple candidates or uncertain ownership | Stop. Reconcile against a verified backup and the identity records with the service owner. Do not promote a user, invent a credential or rerun bootstrap. |

### Interrupted bootstrap

- Never clear, expire or rename the claim, and never delete an orphan to make
  bootstrap retryable. A second invocation must be denied even after a restart.
- For a verified unused installation with no business data, quarantine the
  failed database. With owner approval, provision a **different empty database**,
  apply V001 and V002, and run the normal CLI once there. Switch the application
  only after the checks below. Keep the original database offline.
- For an established environment, restore a known-good consistent snapshot
  containing the verified ADMIN, credential and consumed reservation to an
  isolated target. Reconcile subsequent changes and obtain approval for the
  recovery point before cutover. If no trustworthy state exists, keep writes
  paused and escalate for a reviewed data repair. Never start a fresh database
  over existing data.

### Existing ADMIN with lost access

1. Independently verify the claimant and the original ADMIN UUID through the
   organization's established recovery process. Record authorization and
   notify the account owner through a previously verified channel. An email
   address alone is insufficient.
2. Use an approved, offline maintenance tool with hidden input and logging of
   values disabled. Enforce the same [new password rules](../README.md) as
   bootstrap and use BCrypt cost 12 with a fresh salt. The integration test demonstrates the
   database operation on synthetic data only. If no approved tool is available,
   pause for review rather than entering sensitive values in a shell.
3. With all writers still paused, recheck the account, role and claim. Update
   only `user_credentials.passwordHash` for the exact UUID, matching the expected
   previous hash in the same [conditional update](https://www.mongodb.com/docs/manual/core/write-operations-atomicity/).
   Use journal acknowledgement and disable upsert. Require exactly one match
   and one modification. On a mismatch, timeout or uncertain acknowledgement,
   stop and re-read the state before any further action.
4. Keep the original user, roles, reservation and rate-limit counters unchanged.
   A password change does not [revoke existing access tokens](token-lifecycle.md#already-issued-tokens). For suspected
   compromise, contain access until outstanding tokens can no longer be accepted
   and follow the incident response process.

## 3. Verify before restoring service

- Confirm the intended ADMIN UUID, role, credential count, indexes and consumed
  reservation. Compare the user and claim to the snapshot for an in-place reset.
- In the restricted environment, verify login and an ADMIN-only read with the
  recovered account. Check that invalid credentials fail generically. Exercise
  old-password rejection and a second bootstrap **only in the disposable drill**.
- On unexpected changes, keep traffic isolated and preserve both states. Use
  the reviewed recovery point to restore consistency. Do not reactivate a
  compromised credential. Document the result and obtain sign-off before reopening.

## Disposable rehearsal

Use a dedicated MongoDB instance with no production data or credentials. Set
`MONGODB_URI` and a guard name starting with `api_quarkus_it_` in
`MONGODB_DATABASE`. The suites create their own databases and check an ownership
marker before dropping them.

```powershell
.\gradlew.bat mongoIntegrationTest --tests "*MongoInitialAdminBootstrap*IntegrationTest" --console=plain
```

The drill covers claim contention, interruption before and after the credential
write, denied retries, a conditional credential replacement, a stale write,
and old/new authentication through the CDI repositories. It does not exercise
production backup restoration, an operator's identity checks or HTTP cutover.

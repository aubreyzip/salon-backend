# Project status

Last updated: 2026-11-29. Phases 0–4 are done and committed; Phase 4 is `b187eee`, and CI is green on it. Phase 5 decisions are in ADR-0014, accepted 2026-11-10 (decisions 42–65; 66 added 2026-11-15); Phase 5 is in progress: slice 1 is `d285bec`; slice 2 (in-app notifications) is `d8635f9`; decision 66 and slice 3 (in-app API) are `d9c9cf8`; slices 4 and 5 (delivery worker, push devices, preferences) are `676ce5e`; decisions 67–70 and slice 6 (customer reminders) are `a025dbf`; slice 7 (staff outcome tasks, daily summary) is `f3d4cb9`; slice 8 (`CLIENT_MANAGE`) is uncommitted.

Roadmap: `docs/architecture/initial-architecture-report.md` §14. Binding decisions: `docs/adr/` (index in `docs/adr/README.md`).

## Phases

| Phase | Status | Commit |
|---|---|---|
| 0. Foundation | Done, except the deferred items below | `3429fc6` |
| 1. Identity (registration, login, JWT and refresh tokens, email and phone verification, password reset, audit) | Done | `3612321` |
| 2. Salons and access (salons, branches, staff and roles, invitations, reactivation, review lifecycle, tenant isolation, branch scopes) | Done | `adc074b` |
| 3. Catalog and scheduling (services, sections, offerings, staff skills, opening hours, special days, closures, working hours, time off, availability engine, appointment-conflict boundary) | Done (506 tests), ADR-0012 | `47e8537`, `ee1db7c`, `a088dca` |
| 4. Booking (appointments, idempotency, lifecycle and expiry, salon clients, salon bookings, conflict override, events) | Done (680 tests, randomized-order run green), ADR-0013 | `b187eee` |
| **5. Notifications (outbox, real providers)** | **In progress: slices 1 (booking follow-ups, event snapshots), 2 (in-app notifications), 3 (in-app API), 4 and 5 (delivery worker, devices, preferences), 6 (customer reminders), 7 (outcome tasks, daily summary) and 8 (`CLIENT_MANAGE`) done** | `d285bec` (slice 1), `d8635f9` (slice 2), `d9c9cf8` (slice 3), `676ce5e` (slices 4, 5), `a025dbf` (slice 6), `f3d4cb9` (slice 7) |
| 6. Discovery, favorites, reviews, media | Planned | — |
| 7. Billing (iyzico, e-invoice) | Planned | — |
| 8. Production hardening | Planned | — |

Deferred from Phase 0:
- `.editorconfig`, Spotless and JaCoCo plugins.
- Structured logging configuration and actuator exposure settings.
- Mockito agent configuration: Mockito currently self-attaches with a JDK warning.

## Phase 3 summary (ADR-0012)

- **Modules:** `catalog` and `scheduling`, with dependencies `salons ← catalog ← scheduling`. `salons` gained the public types `SalonDirectory`, `BranchInfo` and `StaffInfo`; `TenantAccess` gained `requireForStaffMember`.
- **Catalog** (`/salons/{id}/services`, `/service-sections`, `/staff/{id}/skills`):
  - platform category taxonomy (13 seeded categories; public `GET /public/service-categories`);
  - salon services with price, duration, buffer, a "starting from" flag and an online-bookable flag; archive and restore;
  - optional salon sections;
  - explicit per-branch offerings with price, duration and buffer overrides;
  - explicit staff skills with a duration override.
  - Public: `GET /public/branches/{id}/services`.
- **Scheduling:**
  - per branch: opening hours, special days and closures (`/salons/{id}/branches/{id}/opening-hours|special-days|closures`);
  - per staff member: working-hour periods per branch (`/salons/{id}/staff/{id}/working-hours`, `PUT .../branches/{id}/working-hours`) and time off (`/salons/{id}/staff/{id}/time-off`).
- **Availability:** `GET /public/branches/{id}/availability?serviceIds=..&from=..&to=..[&staffId=..]`. A pure engine with unit tests, including DST cases.
- **Tests:** engine and value unit tests; integration tests for catalog, scheduling and availability; a race test for the cross-branch hours rule; constraint tests by name; the tenant-isolation matrix extended to every new endpoint (249 cases).
- **Decision 21 boundary (2026-11-05):**
  - Opening hours, special days (set and remove), closures, working hours and time off are checked against future blocking appointments from `scheduling.BlockingAppointments`.
  - There is no implementation until booking, so nothing is blocked yet. Tests use `TestBlockingAppointments`.
  - `ApiException` can carry extra problem members (here `conflictCount` and `appointments`).

## Phase 4 summary (ADR-0013, decisions 27–41; ADR-0005, ADR-0009, ADR-0012 decisions 21–26)

- **Module:** `booking`, with dependencies `salons ← catalog ← scheduling ← booking`.
  - Public: `AppointmentEvent` (domain events, ids only).
  - The extension point `BlockingAppointments` moved to the `salons` root (decision 26). `salons.AppointmentConflicts` holds the shared 409 and override logic.
  - `scheduling.BookableSlots` checks one exact start. `TenantAccess.requireAny` is new, and `SalonPermission.APPOINTMENT_CONFLICT_OVERRIDE` (OWNER, MANAGER).
- **Customer** (`/me/appointments`):
  - book with an `Idempotency-Key`, a staff member or "anyone" (decision 28);
  - list (`UPCOMING`/`PAST`), read, cancel and reschedule until the branch cutoff.
  - Requires a public branch and a verified phone (`403 PHONE_NOT_VERIFIED`).
- **Salon** (`/salons/{id}/appointments`, `/clients`, `/branches/{id}/availability`):
  - walk-in clients;
  - salon bookings: any service and minute, 15 minutes in the past to 365 days ahead, inactive branches too;
  - confirm, reject, cancel (reason required), reschedule, complete, no-show, resolve attention, internal note;
  - filters `needsAttention` and `awaitingOutcome`; history per appointment.
- **Rules:**
  - exclusion constraints for staff (buffer included) and customer (platform-wide, buffer excluded);
  - at most 5 active appointments per customer, under a per-customer lock;
  - bookings take the salon row `FOR SHARE`.
- **Conflicts (decisions 21, 25, 26):** schedule, staff and catalog changes that affect future appointments get `409 SCHEDULE_CONFLICTS_WITH_APPOINTMENTS`. `conflictOverride: {reason}` applies the change and flags the appointments.
- **Jobs:** pending expiry every minute (`FOR UPDATE SKIP LOCKED`), idempotency cleanup hourly (`BookingScheduler`; disabled in tests with `salon.booking.jobs.enabled=false`).
- **Availability:** blocking appointments are absences.
- **Tests (174 new, 680 total):**
  - customer and salon booking, conflicts and override, jobs and events;
  - concurrency: the ADR-0005 acceptance test (8 concurrent bookings, one winner), "any staff" spread, customer overlap and limit races, booking vs. time off, idempotent retries;
  - constraints by name, the time-storage regression, and unit tests (appointment lifecycle, error classification, exact-start check);
  - tenant isolation matrix 339 cases.
- **Defects found and fixed:**
  - Phase 3: local `time` values were stored shifted by the JVM offset (`hibernate.jdbc.time_zone`, ADR-0006). Proven by `LocalTimeStorageIntegrationTests`, then fixed.
  - Phase 4 (found by the acceptance test): exclusion-constraint deadlocks between concurrent bookings returned 500. They are now retried (ADR-0005).

## Phase 5 scope (ADR-0014, accepted; ADR-0011)

ADR-0014 was accepted on 2026-11-10: decisions 42–56 plus the review answers 57–65 (SMS cases, defaults, quiet hours, grace period, summary recipients, `CLIENT_MANAGE` roles, salon reschedules, retention).

- **Notifications:** a `notification` module listening to `AppointmentEvent`s. Messages are built from the immutable history entry (decision 56); the recipient matrix is decision 44.
- **Channels:** persistent in-app notifications plus push, with SMS only for listed cases.
- **Reminders and tasks:** customer reminders 24 hours ahead, preferences and quiet hours, staff outcome tasks and a daily summary.
- **Delivery:** the two-stage outbox (listener, then a delivery worker outside transactions) with idempotency, retries, a delivery log and push devices. Existing identity and invitation messages move onto it (ADR-0011).
- **Providers:** placeholder adapters only; production providers after due diligence (decisions 42, 43).
- **Phase 4 follow-ups:** `CLIENT_MANAGE` for editing walk-in clients (54, 63); no salon cancellation or reschedule after the start (55, 64).

Done in slice 2: the `notification` module with an after-commit listener (`AppointmentNotifications`) that creates in-app notifications from the history entry (recipient matrix in `AppointmentRecipients`, idempotent per source, recipient and kind), Turkish templates (`notification/messages_tr.properties`, rendered by `NotificationTexts`), and the `salons` recipient queries. `notification_delivery` rows come with the delivery worker, because the channel choice needs devices and preferences.

Done in slice 3: `GET /api/v1/me/notifications` (paged, newest first, rendered texts), `GET /api/v1/me/notifications/unread-count`, `POST /api/v1/me/notifications/{id}/read` (idempotent, user-scoped).

Done in slices 4 and 5 (ADR-0014 "Implementation notes"):
- **Delivery rows:** `notification_delivery`, created by the listener with each notification: a push per active device, and an SMS per decision 57, delayed by quiet hours per decision 59.
- **Delivery worker** (`DeliveryWorker`, every 10 s):
  - claims due rows with `SKIP LOCKED` under a 5-minute lease and calls the provider outside transactions;
  - retries at 1 min, 5 min, 30 min, 2 h and 6 h, then marks the delivery failed;
  - takes over expired leases and discards late results;
  - keeps each appointment's deliveries in history order;
  - skips inactive accounts, removed or moved devices and unverified phones;
  - marks invalid tokens failed and deactivates the device.
- **Push port:** `messaging.PushGateway` with a logging placeholder.
- **Devices:** `PUT`/`DELETE /api/v1/me/devices` (an upsert per application id and token; a re-registered token moves to the caller).
- **Preferences:** `GET`/`PUT /api/v1/me/notification-preferences` (reminder channels, defaults per decision 58; used once reminders exist).
- **Listener failures:** failed publications are resubmitted every 5 minutes (`EventPublicationJobs`, up to 20 attempts), and stuck ones are marked failed after 10 minutes (staleness monitor).

Done in slice 6 (with decisions 67–70):
- **Reminders** (decisions 46, 60): a `reminder` per appointment, reconciled from the current appointment after every booking change (`booking.AppointmentStates`). It is scheduled 24 hours before a confirmed start, moved out of quiet hours, recalculated after a reschedule, and cancelled when the appointment is cancelled, rejected or expired.
- **Send job** (`ReminderJobs`, every minute): checks the appointment again, then creates the in-app reminder and its push or SMS per the preferences.
- **Decisions 67–70:** no SMS for an immediate confirmation; an SMS fallback for salon bookings; lapsed appointment deliveries are skipped; at most 10 active devices per user and app. 21:00 now counts as allowed (decision 60's example).

Done in slice 7 (decisions 52, 61, 62):
- **Tasks** (`StaffTasks`, every 5 minutes): a `staff_task` two hours after the end of a still-confirmed appointment, closed when the outcome is recorded. The assigned staff member gets an in-app notification and a push (outside quiet hours).
- **Daily summary:** from 09:00 branch time, the branch's desk members get the count of outcomes outstanding since before 09:00, once a day, if there are any.

Done in slice 8 (decisions 54, 63): `PUT /api/v1/salons/{salonId}/clients/{clientId}` edits a walk-in record's name and phone with the new `CLIENT_MANAGE`.
- Granted to owners, managers and receptionists.
- Receptionists may edit only clients with an appointment in their branches.
- Account-linked records are `409 CLIENT_LINKED_TO_ACCOUNT`.
- Edits are audited with the changed field names only.

Next: identity and invitation messages through the outbox (slice 9), retention (65, slice 10).

## Work log

| Date | Work | Commit |
|---|---|---|
| 2026-11-04 | CI fix: `mvnw` committed without the executable bit (`./mvnw: Permission denied` on the Linux runner) | `a90cce1` |
| 2026-11-04 | Phase 3 decision register (decisions 1–20) agreed; Phase 3 implemented: `catalog` and `scheduling` modules, availability engine, ADR-0012 | `47e8537` |
| 2026-11-04 | Catalog error check: the VS Code "non-exposed type" errors are a stale IDE model (`ModularityTests` passes); `DUPLICATE_SERVICE` moved into `CatalogErrors` | `47e8537` |
| 2026-11-04 | Pre-Phase-4 checks: CI green, `mvnw` line endings and mode, build time (~3 min vs. 20 min limit), first real start of the app (`local` profile, migrations, OpenAPI with all Phase 3 paths), test-log warnings. Adjustments: `INVALID_SERVICES` moved into `SchedulingErrors`; hours kept at a branch a staff member left are now tested and documented | `ee1db7c` |
| 2026-11-05 | Decisions 21–24 recorded. Decision 21 boundary built: extension point `scheduling.BlockingAppointments`, checks on opening hours, special days, closures, working hours and time off (`409 SCHEDULE_CONFLICTS_WITH_APPOINTMENTS`); `ApiException` problem properties; time-off creation takes the salon lock; 13 new tests (506 total) | `ee1db7c` |
| 2026-11-05 | Decisions 25 (override permission) and 26 (staff and catalog changes) recorded; docs reviewed for stale statements | `a088dca` |
| 2026-11-07 | Phase 4 decision register (27–41) agreed, with adjustments to 28 (exact-start candidates, retry), 33 (no automatic completion) and 37 (staff may book inactive branches, 365 days ahead); ADR-0013 | `b187eee` |
| 2026-11-07 | Phase 4 implemented: `booking` module, extension point moved to `salons`, decision 26 checks and the override, salon availability, jobs, events; 174 new tests (680 total) | `b187eee` |
| 2026-11-07 | Defects fixed: shifted `time` storage from `hibernate.jdbc.time_zone` (Phase 3, ADR-0006); exclusion-constraint deadlocks returned 500 (ADR-0005). `PhoneNumbers` moved to `shared` for walk-in phones | `b187eee` |
| 2026-11-08 | Randomized-order run, docs updated (ADR-0001, 0005, 0006, 0007, 0009, 0010, 0012, 0013, index, report, CLAUDE.md), local app start | `b187eee` |
| 2026-11-08 | Status corrected after the Phase 4 commit (docs only) | `8394900` |
| 2026-11-08 | Phase 5 decisions 42–56 recorded in ADR-0014 (proposed), including the review of the Phase 4 event contracts | `7d94fb3` |
| 2026-11-10 | ADR-0014 accepted; review answers recorded as decisions 57–65 | `d285bec` |
| 2026-11-10 | Phase 5 slice 1: salon cancel and reschedule end at the start (decisions 55, 64; defect proven by a failing test first); events carry `historyEntryId`, history entries gain the end and previous slot and are append-only (trigger), public `booking.AppointmentHistory` (decision 56); 3 new tests (683 total) | `d285bec` |
| 2026-11-15 | Phase 5 slice 2: `notification` module; after-commit listener creates in-app notifications from the history entry for the decision 44 recipients (actor excluded, active accounts and memberships only, idempotent); Turkish templates; `SalonDirectory.findActiveMember`/`findMembersWith`; resubmission on restart enabled. Gap found in decision 44 (staff not told about confirmed requests), decided as 66. 18 new tests (701 total), randomized-order run green | `d8635f9` |
| 2026-11-15 | Decision 66 (staff hear about confirmed requests; tests changed first, then the matrix). Phase 5 slice 3: `/me/notifications` list, unread count, mark as read; read time stored at database precision (the first response showed nanoseconds, later reads microseconds, caught by a test). 5 new tests (706 total), randomized-order run green | `d9c9cf8` |
| 2026-11-29 | Phase 5 slices 4 and 5: delivery rows and worker (claims, leases, backoff, ordering, skips, invalid tokens), `PushGateway`, `/me/devices`, `/me/notification-preferences`, SMS cases and quiet hours, scheduled resubmission and staleness. Defect fixed: the logging placeholders wrote full phone numbers and email addresses to the log (KVKK; proven by a failing test first). 29 new tests (735 total), randomized-order run green | `676ce5e` |
| 2026-11-29 | Decisions 67–70 (accepted recommendations: no SMS for immediate confirmations, SMS fallback for salon bookings, lapsed deliveries skipped, device limit). Phase 5 slice 6: customer reminders (reconciliation from the current appointment, send-time checks, preferences, quiet hours); `booking.AppointmentStates`. 21:00 counted as quiet until now, against decision 60's example (rule tests changed first). 22 new tests (757 total), randomized-order run green | `a025dbf` |
| 2026-11-29 | Phase 5 slice 7: staff outcome tasks (2 h after the end, closed by the outcome, per-appointment lock), the desk's daily summary (09:00 branch time, count of open tasks, `notification.item_count`), `AppointmentStates.findAwaitingOutcome`. Found while building: the lapse rule (decision 69) would have skipped every task push, since tasks are about ended appointments; kinds now opt out. 6 new tests (763 total), randomized-order run green | `f3d4cb9` |
| 2026-11-29 | Phase 5 slice 8: `CLIENT_MANAGE` (owners, managers, receptionists) and `PUT /salons/{id}/clients/{clientId}` for walk-in records; branch rule as for reads, linked records `409`, audit without personal data; one new tenant isolation case (345 tests in that class). Tests written first (6 failed with `405`); `StaffRoleTest` updated for the new permission. 12 new tests (6 endpoint tests, 6 tenant isolation cases; 775 total), randomized-order run green | uncommitted |

## Open product decisions

| Topic | Current behavior | Recommendation / when |
|---|---|---|
| Editing walk-in client records | `CLIENT_MANAGE` (owners, managers, receptionists, branch-scoped) edits name and phone (slice 8) | Decided: ADR-0014 decisions 54, 63 |
| Receptionist editing a walk-in they just created | Not possible until it has an appointment in their branch (same rule as reading it, decision 36) | Keep: the record becomes editable with its first booking |
| Merging duplicate client records (walk-in vs. linked) | Not merged | Later phase (ADR-0013) |
| Salon cancelling a past, still confirmed appointment | Allowed until an outcome is recorded (deviates from decision 29) | Decided: only before the start (ADR-0014 decision 55); salon reschedules too (64); fixed in Phase 5 (`409 APPOINTMENT_ALREADY_STARTED`) |
| Notifying customers of salon-side changes | In-app notifications per the recipient matrix, plus push and SMS deliveries (decisions 45, 57, 59), sent through placeholder providers | Decided: ADR-0014 decisions 44, 45, 57; real providers after due diligence (43) |
| SMS for immediate confirmations, salon bookings; lapsed messages; device limit | Implemented | Decided: ADR-0014 decisions 67–70 (2026-11-29) |
| Web push | Not supported (`IOS`, `ANDROID` only) | Decided: add a `WEB` platform when the web client needs push (additive) |
| Reminder for a request confirmed less than 24 hours ahead | None (the confirmation just told the customer; reading of decision 46, which names booking and rescheduling) | Keep; confirm with the product owner |
| Stylist not told about a confirmed booking request | Fixed: the assigned staff member gets "New booking" when the salon confirms a request | Decided: ADR-0014 decision 66 (amends 44), 2026-11-15 |
| Reminders for unrecorded outcomes (`awaitingOutcome`) | Staff task 2 h after the end plus the desk's daily summary at 09:00 (slice 7) | Decided: ADR-0014 decisions 52, 61, 62 |
| Task notification after the outcome is recorded | Stays as it was (unread if unread); only the task closes | Recommended: mark it read when the task closes, so the badge clears; needs a decision |
| Tasks for old unmarked appointments | Only appointments that ended within the last 50 hours get a task (older ones, e.g. from before this slice, stay visible through `awaitingOutcome`) | Keep |
| Branch-scoped managers | Managers are salon-wide | Keep, unless explicitly changed (ADR-0010) |
| Staff self-service profile | Staff cannot edit their own profile | Add a `/me` profile endpoint when clients need it |
| Editing a salon while `PENDING_REVIEW` | Allowed | Decide before launch (admin may review a moving target) |
| Auditing failed security attempts (e.g. wrong-account invitation use) | Not audited | Consider in Phase 8 |
| Category taxonomy changes | Seeded by migration; no admin endpoint | Add admin editing when the list needs to change often |
| Report decisions D6–D19 (report §13) | D6, D7, D19 accepted in ADR-0012; D8, D14, D15 in ADR-0013; D11 implemented | Revisit per phase |
| Hosting region (KVKK), vendors, e-invoice integrator (D16, D17) | Direction set (ADR-0014 decisions 42, 43): prefer Turkey-based hosting; providers after technical and legal due diligence; FCM only a candidate | Provider selection does not block Phase 5; e-invoice before Phase 7 |

## Known limitations

- **Messaging:** identity and invitation emails and SMS are still sent synchronously inside transactions, through logging placeholders only; they move to the outbox later in Phase 5 (ADR-0011). Appointment notifications already use the outbox. No real provider exists for any channel yet (ADR-0014 decision 43), and `DELIVERED` is never set (no provider receipts).
- **Web refresh cookie:** the web cookie variant of the refresh endpoint is not built; refresh tokens are sent in the body (ADR-0003).
- **Districts:** stored as free text; only the 81 provinces are reference data.
- **Concurrency tests:** they use MockMvc in one JVM, not real HTTP. The salon row lock (now also taken `FOR SHARE` by every booking) and the booking path have not been load-tested (Phase 8).
- **Rate limits:** public availability and booking have no rate limit yet (Phase 8). A customer is limited only by the 5-appointment rule.
- **Overlapping working hours across branches** are prevented by the application under the salon row lock, not by a database constraint (ADR-0012).
- **Hours at a branch a staff member left** are kept (unassigning does not delete them; `salons` cannot depend on `scheduling`). They no longer produce availability, but they still count in the cross-branch overlap check, so new hours elsewhere can get `409 WORKING_HOURS_CONFLICT` naming the old branch. Clearing them (`PUT .../branches/{old}/working-hours` with no periods) is always allowed. A cleanup through a `salons` membership event is possible if this proves confusing.
- **DST fall-back:** a local time that occurs twice is offered only at its earlier instant. Turkey has no DST, so this matters only for future markets.
- **Time format:** responses carry local times as `"09:00:00"`; requests accept `"09:00"`.
- **Overrides on bodiless endpoints** (archive, deactivate, delete special day, remove offering) need an optional JSON body; some HTTP clients cannot send a body with `DELETE` (ADR-0013).
- **Expiry precision:** the job runs every minute, so a pending appointment can stay `PENDING` up to a minute after its deadline. Confirming it then fails (`409`), and it still blocks the slot until the job runs.
- **Unmarked past appointments** stay `CONFIRMED` until staff record the outcome (decision 33).

## Environment notes (this machine)

- JDK 25 is installed at user level, and `JAVA_HOME` points to it. Restart VS Code and terminals if `java -version` still shows 21.
- Docker Desktop must be running for tests (Testcontainers) and `spring-boot:run` (Compose). It is installed per user (`%LOCALAPPDATA%\Programs\DockerDesktop`).
- The JVM default zone here is Europe/Istanbul (+03:00), unlike CI (UTC). Time-zone bugs can show only locally (see ADR-0006).
- The GitHub CLI is logged in: check CI with `gh run list` (repository `aubreyzip/salon-backend`). Since Phase 4 the CI build takes about 6.5 minutes (job limit 20 minutes).
- CI: `mvnw` must stay executable in git (mode `100755`, fixed in `a90cce1`). Files created on Windows lose the bit: use `git update-index --chmod=+x <file>`.

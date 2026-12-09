# salon-backend

Backend REST API for **Salon**, a multi-tenant salon/hairdresser appointment SaaS (initial market: Turkey). It serves separate web and mobile clients.

**Start here:** `docs/project-status.md` covers which phases are done, the next phase's scope, open product decisions and known limitations.

Binding decisions: `docs/adr/` (index: `docs/adr/README.md`). Read the relevant ADR before changing anything it covers. Original reasoning and roadmap: `docs/architecture/initial-architecture-report.md`; where it conflicts with an ADR or the code, the ADR or code wins (see the "Superseded" list at its top).

## Workflow

- Work phase by phase as in the roadmap (report §14). Do not start the next phase without the user's go-ahead.
- Never commit or push unless the user asks.
- Before reporting work as done, run `./mvnw clean verify` and a randomized-order run (see Testing rules). Report the real counts and failures.
- When behavior or a decision changes, update the affected ADR, `docs/project-status.md` and this file in the same change. Describe open product questions instead of inventing behavior.

## Stack

- Java 25 (Temurin), Spring Boot 4.1.x, Maven (use the wrapper `./mvnw`)
- PostgreSQL 18, Flyway (plain SQL), Spring Data JPA / Hibernate 7
- Spring Security + OAuth2 Resource Server (self-issued JWTs, ADR-0003)
- Spring Modulith 2.x, springdoc-openapi 3.x
- Tests: JUnit 5, AssertJ, Mockito, Testcontainers 2 (PostgreSQL), spring-security-test

## Commands

- Build and all tests: `./mvnw verify` (needs Docker running for Testcontainers)
- Run locally: `./mvnw spring-boot:run -Dspring-boot.run.profiles=local` (starts `compose.yaml` PostgreSQL automatically). The `local` profile enables a throw-away JWT key and the logging email, SMS and push placeholders: verification codes appear in the application log (destinations are masked).
- Run with a throwaway Testcontainers database instead: run `TestSalonBackendApplication` from the IDE (also uses `local`)
- API docs while running: `/swagger-ui.html`, `/v3/api-docs`
- Windows: use `mvnw.cmd`. `JAVA_HOME` must point to JDK 25.
- Without the `local` profile, startup fails unless `salon.security.jwt.private-key` / `public-key` (PEM) are set. This is intentional.

## Module rules (ADR-0001)

- Base package `com.salon`. Each direct sub-package is a Modulith module (`com.salon.booking`, ...).
- Other modules may only use types in a module's **root package**. Sub-packages (`web`, `application`, `domain`, `infrastructure`) are internal.
- Reference other modules' data by ID only. No JPA associations across modules.
- Cross-module side effects go through domain events + `@ApplicationModuleListener`. Listeners must be idempotent.
- `ModularityTests` must stay green. Never weaken it to make a change pass.
- `shared` holds only small cross-cutting primitives: `BaseEntity`, `Ids`, `ApiException`, `CurrentUserId`, `SecureTokens`, `EmailAddresses`, `PhoneNumbers` (Turkish mobile to E.164, masking), error handling, `Clock`, paging config. No business logic.
- Current modules and their public (root-package) APIs:
  - `identity`: accounts, tokens, security config. Public: `UserDirectory`, `UserSummary`, `AccountMessageRequested` (event: a code or notice to send), `AccountMessages` (builds it at send time and mints the code; for the delivery worker only).
  - `audit`: `AuditLog`, `AuditRecord`.
  - `messaging`: `EmailGateway`, `SmsGateway`, `PushGateway` (`PushMessage`, `PushResult`: submitted or invalid token), `OutgoingMessage` (`EmailMessage` or `SmsMessage`). Logging placeholders until providers are chosen; they log masked destinations only. Only `notification`'s `DeliveryWorker` calls the gateways.
  - `salons` (package `com.salon.salons`): salons, branches, staff and roles, invitations, provinces. Public: `TenantAccess`, `SalonMembership`, `StaffRole`, `SalonPermission`, `PermissionScope`, `SalonDirectory` (salon, branch and staff facts plus `lockSalon`/`ensureModifiable` for other modules, `lockSalonShared` for bookings, `findActiveMember`/`findMembersWith` for notification recipients), `BranchInfo`, `StaffInfo`, extension point `BlockingAppointments` / `BlockingAppointment` (implemented by booking), `AppointmentConflicts` (the shared 409 and override), `ConflictOverride`, `StaffInvitationIssued` (event), `InvitationMessages` (builds the invitation email at send time and mints the token; for the delivery worker only).
  - `catalog`: service categories (platform taxonomy), sections, services, branch offerings, staff skills (ADR-0012). Public: `ServiceCatalog`, `BookingRequirements`.
  - `scheduling`: opening hours, special days, closures, working hours, time off, availability engine (ADR-0012). Public: `BookableSlots` (one exact start, customer or salon rules).
  - `booking`: appointments, salon clients, idempotency, lifecycle and expiry jobs (ADR-0013). Public: `AppointmentEvent` (domain events, ids only, each with the `historyEntryId` of its change), `AppointmentHistory` (reads that immutable entry; ADR-0014 decision 56), `AppointmentStates` (current state for reminders and outcome tasks only: one appointment's status, start and last scheduling time; confirmed appointments awaiting an outcome).
  - `notification`: in-app notifications from domain events, their push and SMS deliveries (`DeliveryWorker`), account messages (codes and invitations, `AccountMessageDeliveries`), customer reminders (`ReminderReconciliation`, `ReminderJobs`), staff outcome tasks and the desk's daily summary (`StaffTasks`), push devices and reminder preferences, retention of notifications, deliveries and completed event publications (`RetentionJobs`) (ADR-0014). Endpoints: `/me/notifications`, `/me/devices`, `/me/notification-preferences`. No public API: nothing depends on it. Notifications and devices are user-scoped: load them by `(id, userId)`. It depends on `booking`, `salons`, `identity` and `messaging`.
- Dependencies: `salons ← catalog ← scheduling ← booking`. Lower modules must not depend on higher ones.
- Entities extend `BaseEntity` (UUIDv7 id assigned on construction, `@Version`). Inject `Clock` for "now".
- Business errors: throw `ApiException(status, CODE, detail)`. Services that must persist state before failing (failed logins, code attempts) use `@Transactional(noRollbackFor = ApiException.class)`.
- Interfaces (ports) only for external systems. No interface-per-service, no separate persistence model. One exception: an extension interface in a module's root package that a *dependent* module implements, when an answer is needed synchronously and a direct call would be a cycle (ADR-0001; e.g. `salons.BlockingAppointments`). Inject all implementations; none means "nothing to report".
- Changes that affect future appointments must go through `salons.AppointmentConflicts.check` (ADR-0012 decisions 21, 25, 26). It returns `409 SCHEDULE_CONFLICTS_WITH_APPOINTMENTS`, listing only the appointments the caller may view, or applies the caller's `conflictOverride` (needs `APPOINTMENT_CONFLICT_OVERRIDE`) and flags them. It covers:
  - schedule changes that remove time, via `ScheduleConflicts`;
  - staff deactivation, branch unassignment, `bookable = false`, skill removal, service archiving and offering removal.
  - Never silently invalidate appointments. New such changes accept `@Valid ConflictOverride conflictOverride` in the body; bodiless ones take `ConflictOverride.Body` as an optional body.
- Booking (ADR-0013):
  - Lock order is the idempotency key, then the customer lock (`CustomerLocks`), then the salon row `FOR SHARE`, then the staff lock (`StaffLocks`, right before writing the appointment, for the staff member it is written for). Never take them in another order. Every new path that writes a blocking appointment takes the staff lock (see `StaffLocksIntegrationTests`).
  - Bookings and reschedules run through `BookingExecutor` (idempotency, deadlock retries, constraint translation). The exclusion constraints are the final arbiter.
  - Status changes are `Appointment` methods; every change is recorded with `AppointmentRecorder` (history + event). History entries are append-only (a trigger rejects `UPDATE`); consumers describe a change from its entry, never from the current appointment row. Event records change additively only.

## API conventions

- All endpoints under `/api/v1`. Areas: `/public`, `/auth`, `/me`, `/salons/{salonId}`, `/admin`.
- Request/response DTOs are Java records. Never serialize JPA entities.
- Get the caller with `@CurrentUserId UUID userId` (from the access token), not by parsing the JWT yourself.
- Paged endpoints return `Page<T>`. It is serialized as `{"content": [...], "page": {...}}` (max page size 100).
- Errors are RFC 9457 `ProblemDetail` with a stable `code` field.
- Changes within v1 are additive only (mobile apps in the field cannot be updated instantly).
- Booking and payment-initiating POSTs require an `Idempotency-Key` header.

## Database rules (ADR-0004, ADR-0005, ADR-0006)

- The schema is owned by Flyway. `ddl-auto` stays `validate`.
- Migrations live in `src/main/resources/db/migration/<module>/`. Names use timestamps: `V2026_11_02_1200__description.sql`. **Never edit a merged migration.** Add a new one instead.
- Every tenant-owned table has a non-null `salon_id`. Same-tenant references use composite foreign keys.
- Index every foreign key column. Prefer `CHECK`/`UNIQUE`/exclusion constraints over application-only checks.
- Moments: `Instant` / `timestamptz`. Local schedules: `LocalTime` + branch IANA `time_zone`. Money: `BigDecimal` / `numeric(12,2)` + currency. Never set `hibernate.jdbc.time_zone`: it shifts `time` values by the JVM offset (ADR-0006).
- Use `Locale.ROOT` for case normalization (Turkish `İ/ı` problem).
- `spring.jpa.open-in-view` is false: load what you need inside the transaction.

## Security rules (ADR-0002, ADR-0003, ADR-0010)

- Every salon-scoped service method calls `TenantAccess` before touching tenant data. Non-members get 404 `SALON_NOT_FOUND`, members without permission 403 `INSUFFICIENT_PERMISSION`, branches outside the member's scope 403 `BRANCH_NOT_ASSIGNED`.
- Check permissions, never role names. Role → permission mapping and branch scope live in `StaffRole`.
- Pick the right `TenantAccess` check (`requireMember` is for member-wide reads):
  - `require`: salon-level work (settings, branch setup, staff, catalog).
  - `requireInBranch`: branch-specific operational work (appointment books, schedules, clients).
  - `requireForStaffResource`: one staff member's schedule or appointments in a branch (`*_ANY` or own via `*_OWN`).
  - `requireForStaffMember`: one staff member's resource without a branch, e.g. time off (`*_ANY` or own via `*_OWN`; branch-scoped members need a shared branch).
  - `requireAny`: salon-level work any one of several permissions allows (e.g. creating a walk-in client).
  - Appointments: reads per `APPOINTMENT_VIEW_ANY` (covered branches) or `_OWN`; not visible means `404 APPOINTMENT_NOT_FOUND`. Changes via `requireForStaffResource(APPOINTMENT_MANAGE_ANY, _OWN)`. Clients need `CLIENT_VIEW`, branch-scoped holders only see clients with appointments in their branches (ADR-0013 decision 36). Editing walk-in records needs `CLIENT_MANAGE` with the same branch rule; linked records are `409 CLIENT_LINKED_TO_ACCOUNT` (ADR-0014 decision 54).
  - Filter lists with `SalonMembership.branchRestriction()`.
  - Branch assignments never grant permissions.
- Load tenant data by `(id, salonId)` (e.g. `findByIdAndSalonId`), never by id alone. Other tenants' resources return 404.
- New salon-scoped endpoints must be added to `TenantIsolationIntegrationTests`.
- Membership changes (staff create/update/deactivate/invite, invitation acceptance) first lock the salon row (`SalonRepository.findByIdForUpdate`), then check access, then `ensureModifiable()`. The lock prevents races such as two owners demoting each other at once; checking access before `ensureModifiable()` keeps a salon's suspension hidden from outsiders. Follow the same pattern for any future salon-wide invariant. Other modules use `SalonDirectory.lockSalon` / `ensureModifiable` (e.g. working hours: no overlap across branches).
- Every change to salon-scoped data in other modules calls `SalonDirectory.ensureModifiable` (suspended salons are read-only).
- Public (customer) endpoints load branches with `SalonDirectory.findPublicBranch`: only active branches of `ACTIVE` salons; everything else is `404 BRANCH_NOT_FOUND`.
- Never log tokens, passwords, OTPs, or unmasked phone numbers or emails (KVKK).
- No secrets in the repository. Configuration comes from environment variables. `.env` is git-ignored.

## Messaging rules (ADR-0011)

- Nothing is sent inside a business transaction. Every email, SMS and push goes through the after-commit transactional outbox (Modulith event publication registry): events carry ids only, a listener creates `notification_delivery` rows, and `DeliveryWorker` sends them. Never call a gateway anywhere else.
- Account messages (ADR-0011 "Implementation (slice 9)"): `identity` publishes `AccountMessageRequested` (verification, password reset and phone codes, duplicate registration notice), `salons` publishes `StaffInvitationIssued`. `AccountMessageDeliveries` creates one delivery per message (`message_kind`, `source_id`, no notification; unique per kind and source). In its claim transaction the worker asks `identity.AccountMessages` / `salons.InvitationMessages` for the message, which mint a new code or token and store only its hash; every attempt mints anew, so a failed attempt's secret never works. Messages that no longer apply (code replaced, used or expired; invitation cancelled, accepted or expired) are `SKIPPED` (`NO_LONGER_VALID`). Until the first send a challenge has no `code_hash` and an invitation no `token_hash`. Their texts are Turkish resource bundles: `identity/messages_tr.properties`, `salons/messages_tr.properties` (MessageFormat: write a single quote as two).
- Retention (decision 65): `RetentionJobs` (daily, 03:30 Istanbul) deletes the delivery log after 90 days, notifications after 12 months (deliveries first) and completed event publications after 7 days. Anything that references `notification` must allow its deletion (`ON DELETE SET NULL` or deleted with it). New personal data needs a retention decision; do not invent one.
- Appointment notifications (ADR-0014): `notification.AppointmentNotifications` is an `@ApplicationModuleListener` (after commit, async, own transaction, no network calls). It builds content from the history entry the event names, never from the current appointment; recipients follow decision 44 (`AppointmentRecipients`); notifications are unique per source, recipient and kind. Templates are `notification/messages_tr.properties` (MessageFormat: write a single quote as two). New kinds also extend `notification_kind_ck`.
- Deliveries (outbox stage 2): the listener creates `notification_delivery` rows with each new notification: a push per active device, an SMS only in the cases of decision 57, due after quiet hours per decision 59 (`DeliveryRules`). Only `DeliveryWorker` calls `PushGateway`/`SmsGateway` for them: claim (`SKIP LOCKED`, lease) in one transaction, the provider call outside any transaction, the result in another, discarded if the claim was taken over. Tokens and phone numbers are resolved at send time and never stored in deliveries or logged; provider errors are logged by type only. A push is at most `SUBMITTED`, never "delivered". Deliveries for an appointment that has started are skipped (`LAPSED`).
- Reminders (decisions 46, 60): reconciled from the **current** appointment (`booking.AppointmentStates`) after every booking change, never from the event, so event order does not matter; the send job checks the appointment again and creates the notification and deliveries per the reminder preferences. Quiet hours are 21:00–09:00 branch time, 09:00 and 21:00 themselves allowed (`DeliveryRules`).
- Staff outcome tasks (decisions 52, 61, 62): `StaffTasks` creates a task two hours after a still-confirmed appointment's end and closes it on `Completed`/`NoShow`, both under a per-appointment advisory lock (`AdvisoryLocks`); the desk summary counts open tasks once per branch and local day from 09:00. Tasks and summaries never lapse (`NotificationKind.lapsesAtStart`). New kinds about ended appointments must opt out there too.

## Testing rules

- Use PostgreSQL via Testcontainers for anything touching the database. **Never H2.**
- Integration tests use `@IntegrationTest` (shared context and container, MockMvc, recording email/SMS gateways with `lastCodeSentTo(...)`). Use unique emails and phone numbers per test, since the database is shared.
- Codes and invitations go out through the outbox. The recording email and SMS gateways flush it before every read (`sentTo`, `lastCodeSentTo`, `failedTo`): `TestOutbox.flush()` waits for the listeners and runs `DeliveryWorker.deliverDue()` once. Read them only when you mean "what has been delivered by now". `TestOutbox.awaitListeners()` waits without sending. `failedTo(...)` returns what the provider was asked to send while `failDeliveryTo` was on. `NotificationDelivery` rows of a user include their account messages: filter on `notificationId != null` for notification deliveries.
- Drive the API with the `TestApi` bean: `signUp(name)` / `signUp(name, email)`, `uniqueEmail()`, `makePlatformAdmin`, `createSalon`, `createBranch`, `approveSalon` (makes it `ACTIVE`/public), `createService`, `addMember` (invite + accept), `lastInvitationTokenSentTo`, `signUpCustomer` (verified phone), `verifyPhone`, `uniqueMobile()`, `get/post/put/delete/perform`, `postWithKey`/`performWithKey` (`Idempotency-Key`).
- Booking tests use the `BookableSalon` fixture (`com.salon`): an approved salon open 09:00–18:00, `service`, `staff`, `member`, `bookingPolicy`, `book`/`booked`, `walkIn`, `bookAtSalon`, `at(day, "10:00")`, `DAY` (three days ahead).
- `TenantIsolationIntegrationTests` resolves `{salon}`, `{branch}`, `{staff}`, `{service}`, `{section}`, `{offered}` (a service always offered at `{branch}`) and `{unknown}` (an id that exists nowhere) in paths and bodies. Endpoints that need an `Idempotency-Key` set the record's last flag. Matrix cases must be idempotent; deletes by id go in `deletesAreLimitedToMembersWithPermission`.
- `TestBlockingAppointments` (`com.salon`, in the shared integration context) is a second source of blocking appointments next to booking, for appointments at arbitrary times: `add(salonId, branchId, staffId, [serviceIds,] start, blockEnd)`, `flagReason(id)`, `clear(salonId)` (call it in `@AfterEach`).
- Booking and notification jobs are disabled in tests (`salon.booking.jobs.enabled=false`, `salon.notification.jobs.enabled=false`); call `BookingJobs`, `DeliveryWorker.deliverDue()`, `ReminderJobs.sendDue()`, `StaffTasks.createDueTasks()`/`sendDailySummaries(at)` (pass a fixed branch-local time), `RetentionJobs.purge()` (age rows by moving `created_at` back with SQL) and `EventPublicationJobs` directly. Move appointments into the past with SQL on `start_at`, `end_at` and `block_end_at` (see `StaffTaskIntegrationTests`). The worker sends every due delivery in the shared database, so assert on your own users' deliveries. To skip waits (backoff, quiet hours, a reminder's 24 hours), set `due_at` in the past with SQL (`notification_delivery`, `reminder`). Never leave an `event_publication` incomplete: other tests wait for none. Check events with `@RecordApplicationEvents`. Module listeners run asynchronously after commit: before asserting their effects, wait until `event_publication` has no row with `completion_date IS NULL` (Awaitility, see `AppointmentNotificationIntegrationTests`), and do not assert the order of rows they create.
- Availability tests: use dates a few days ahead (default policy: 60 minutes notice, 60 days advance). The engine itself is tested without Spring (`AvailabilityEngineTest`, including DST cases with `Europe/Berlin`).
- Race tests use `Concurrently.run(...)` and assert on the database state afterwards. Simulate email outages with `RecordingEmailGateway.failDeliveryTo(email)`, and SMS and push outages with `RecordingSmsGateway.failDeliveryTo(phone)` and `RecordingPushGateway.failDeliveryTo(token)` (always restore them in `finally`). `RecordingPushGateway` also has `reportInvalid(token)`, `duringNextSendTo(token, action)` and `sentTo(token)`.
- Check database constraints by name with direct SQL (see `SalonDatabaseConstraintsIntegrationTests`).
- Tests must not depend on execution order. Verify with `-Djunit.jupiter.testclass.order.default=org.junit.jupiter.api.ClassOrderer$Random -Djunit.jupiter.testmethod.order.default=org.junit.jupiter.api.MethodOrderer$Random`.
- Pure domain logic (especially the availability engine) gets plain unit tests without Spring.
- Spring Boot 4: use `@MockitoBean` (not `@MockBean`); add `@AutoConfigureMockMvc` for MockMvc in `@SpringBootTest`.

## Do not add without an explicit decision

Lombok, H2, Liquibase, Redis, message brokers, Spring Cloud, Quartz, WebFlux/R2DBC, Spring Authorization Server, an external IdP, GraalVM native, MapStruct.

## Code style

- Follow the generated Initializr style: tabs for indentation in Java and XML.
- Constructor injection only; no field injection.

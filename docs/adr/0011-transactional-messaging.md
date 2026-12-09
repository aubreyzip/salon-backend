# ADR-0011: Messages are delivered after commit through a transactional outbox (Phase 5)

- Status: Accepted; implemented in Phase 5. ADR-0014 (accepted) details the Phase 5 design: two stages, with the listener writing notifications and a delivery worker calling providers outside transactions. Both stages exist for appointment changes: the listener writes in-app notifications and their push and SMS deliveries, and the delivery worker (`DeliveryWorker`) sends them outside transactions with leases, retries and backoff. Failed publications are resubmitted on restart (`spring.modulith.events.republish-outstanding-events-on-restart`) and every 5 minutes (`EventPublicationJobs`); stuck ones are marked failed by the staleness monitor (`spring.modulith.events.staleness.*`). Since slice 9 (2026-12-07), identity and invitation messages use the same outbox; see "Implementation (slice 9)" below. Nothing is sent synchronously any more.
- Date: 2026-11-03

## Context: behavior in Phases 1–4 (replaced in Phase 5 slice 9)

Email and SMS (`EmailGateway`, `SmsGateway` in module `messaging`) are called **synchronously inside the business transaction**. This covers verification codes, password reset codes, phone OTPs and staff invitations. Only logging placeholders exist.

Verified by tests:
- If sending fails, the exception rolls back the whole transaction: no staff member, no invitation, no audit row. An earlier invitation stays valid because its revocation is rolled back too (`SalonAuditAndMessagingIntegrationTests`). The caller gets `500 INTERNAL_ERROR`.

Limitations:
1. **Sent, then rolled back.** If the message goes out and the transaction then fails (constraint or optimistic-lock conflict at flush/commit, connection loss, timeout), the recipient holds a code or invitation token that does not exist.
2. **Provider latency inside the transaction.** A real provider call would hold a database connection open, and for membership changes also the salon row lock (ADR-0002 implementation notes). That would serialize all membership changes of a salon behind the provider.
3. **No retries.** A transient provider failure fails the user's request.
4. **Unspecific error.** Provider failures surface as a generic 500.

**Rule until Phase 5:** only non-blocking placeholder gateways are allowed. A real provider must not be plugged into the synchronous path. (Slice 9 removed that path; the tests above were replaced by the outbox tests listed under "Implementation (slice 9)".)

## Decision (Phase 5)

Use a **transactional outbox** based on the Spring Modulith event publication registry that is already in place (`spring-modulith-starter-jpa`, `event_publication` table created by Flyway).

1. **Business transactions publish events, not messages.** For example `StaffInvitationIssued(invitationId, salonId)` or `VerificationCodeRequested(challengeId)`, published with `ApplicationEventPublisher`. The registry stores the publication in the same transaction as the business data: if the transaction rolls back, nothing is published and nothing is sent.
2. **Delivery happens after commit.** `@ApplicationModuleListener` handlers in module `notification` run after commit, asynchronously, in their own transaction. They load current state and skip deliveries that no longer apply (e.g. an invitation cancelled before delivery).
3. **Secrets are minted at delivery time and never stored in plain text.** Events carry ids only, because serialized events are stored in `event_publication`. The listener generates the invitation token or OTP, stores only its hash, commits, then sends.
   - If sending fails, the retry mints a new secret and replaces the hash, so only a delivered secret can ever work.
   - If the listener's own commit fails, nothing is sent.
   - Schema change in Phase 5: `staff_invitation.token_hash` and `verification_challenge.code_hash` become nullable until delivery, plus a delivery status.
4. **At-least-once delivery, with idempotency.** A `notification` record per (source event, channel, recipient) with a unique key and the provider message id. Failed publications are retried (resubmission of incomplete publications on startup and on a schedule, with backoff). Publications that keep failing are marked failed and alerted on (Modulith staleness monitoring) [verify exact property names in the Modulith 2.1 docs when implementing].
5. **API behavior.** Requests that trigger messages answer `202 Accepted` without waiting for the provider. Users can request a resend (existing endpoints). Provider outages no longer fail business operations.

Alternatives rejected:
- **Sending in `afterCommit` (TransactionSynchronization):** avoids messages for rolled-back transactions, but loses messages on crash or provider error and has no retry. Acceptable at most for non-critical notifications.
- **A message broker:** unnecessary in a modular monolith (ADR-0001).
- **A custom outbox table:** equivalent to the registry already present.

## Consequences

- Delivery is decoupled from request latency and from the salon row lock.
- The secret-at-delivery rule keeps plaintext codes and tokens out of the database, including the outbox.
- Rate limits stay on request time (they count challenge and invitation rows).
- Phase 5 tests must cover:
  - a rolled-back transaction sends nothing;
  - a provider failure is retried and the earlier secret is invalidated;
  - a duplicate delivery produces one message;
  - an invitation cancelled before delivery is not sent.

## Implementation (slice 9, 2026-12-07)

How the decision was built. Where it differs from the text above, this section and the code win.

- **Events** (ids only):
  - `identity.AccountMessageRequested(kind, sourceId, userId)`: the kinds are `EMAIL_VERIFICATION`, `PASSWORD_RESET` and `PHONE_VERIFICATION` (the source is the verification challenge), and `DUPLICATE_REGISTRATION` (the source is the user; the "someone tried to register with your address" notice).
  - `salons.StaffInvitationIssued(invitationId, salonId)`.
  - They are published in the requesting transaction, so a rolled-back request leaves nothing to send.
- **Stage 1** (`notification.AccountMessageDeliveries`, after commit): creates one `notification_delivery` row per message, due now, with `message_kind` and `source_id` instead of a notification. It is unique per kind and source, so a redelivered event creates nothing twice. Invitations have no `user_id`: the address may have no account.
- **Stage 2** (`DeliveryWorker`, the same worker as for notifications):
  - In its claim transaction, it asks the owning module to build the message: `identity.AccountMessages` or `salons.InvitationMessages`. That module mints a new code or token and stores its hash. The worker sends after that transaction has committed. This is the "listener mints, commits, then sends" of decision 3, moved to the worker, which is where ADR-0014 places provider calls.
  - **Retries:** a failed send is retried with the same backoff as notifications (1 min to 6 h). Each attempt mints a new secret, so the secret of a failed attempt never works.
  - **Lost result:** if the provider accepted a message but the result was never recorded (a crash), the lease expires and the retry sends a second message with a new code. Only the latest one works.
- **No longer applicable:** the delivery is `SKIPPED` (`NO_LONGER_VALID`), and nothing is minted, when at send time:
  - the challenge was replaced by a newer request, used, expired or ran out of attempts;
  - the invitation was accepted, cancelled, replaced or expired;
  - the account is gone (duplicate notice).
  
  So a code requested twice before delivery is sent once, and a cancelled invitation is never sent.
- **Expiry:** unchanged. A code is valid for its lifetime from the request (15 minutes by email, 5 by SMS), and an invitation for 7 days from issue. The text states the time left when it is sent, rounded up.
- **Schema:**
  - `verification_challenge.code_hash` and `staff_invitation.token_hash` are nullable until the first send. Such a challenge cannot be checked, and such an invitation cannot be accepted.
  - `notification_delivery` gains `message_kind`, `source_id` and the `EMAIL` channel. `notification_id` and `user_id` become nullable, and check constraints keep the two kinds of rows apart.
  - The delivery status is kept on the delivery row only, not duplicated on the challenge or invitation (decision 3 had suggested "plus a delivery status" there).
- **API:**
  - Unchanged: the endpoints already answered `202 Accepted` (registration, resend, forgot password, phone code, invitation resend) or `201 Created` (staff with an invitation). ADR-0014 keeps the status codes.
  - Provider outages no longer fail these requests, and resends work as before.
  - The texts are still built by `identity` and `salons`. Since 2026-12-08 they are Turkish, from resource bundles (`identity/messages_tr.properties`, `salons/messages_tr.properties`); before that they were English, as since Phase 1. The phone code SMS fits one Unicode SMS segment (70 characters).
- **Latency:** a message goes out on the worker's next run, every 10 seconds (`salon.notification.jobs.delivery-interval`, a fixed delay after the previous run). Locally, codes appear in the log within about 10 seconds.
  - Behind a backlog it can wait longer: the worker sends in due order, 50 per batch, one provider call at a time.
  - Open decision (`docs/project-status.md`): wake the worker when a delivery is created and send account messages first, before a real provider goes live.
- **Tests** (`AccountMessageOutboxIntegrationTests`, `SalonAuditAndMessagingIntegrationTests`):
  - code minted at send and stored only as a hash;
  - a rolled-back request sends nothing;
  - a failed send is retried with a new code and the failed code never works;
  - a superseded code is not sent;
  - a redelivered event sends one message;
  - an invitation cancelled before delivery is not sent;
  - an invitation is delivered after a provider outage;
  - a provider outage no longer fails staff creation;
  - a resend replaces the earlier invitation even while the provider is down.

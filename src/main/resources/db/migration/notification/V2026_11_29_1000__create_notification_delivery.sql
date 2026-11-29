-- Push devices (ADR-0014 decision 53). A user may register several; each registration names the
-- app it belongs to, so a later staff app needs no redesign. A token is unique per app:
-- registering it again moves it to the signed-in user (shared devices). Tokens the provider
-- reports as invalid are deactivated, not deleted. The token is resolved only at send time and
-- never logged unmasked (KVKK).
CREATE TABLE push_device
(
    id             UUID        NOT NULL,
    user_id        UUID        NOT NULL,
    application_id TEXT        NOT NULL,
    platform       TEXT        NOT NULL,
    token          TEXT        NOT NULL,
    active         BOOLEAN     NOT NULL,
    registered_at  TIMESTAMPTZ NOT NULL,
    last_seen_at   TIMESTAMPTZ NOT NULL,
    deactivated_at TIMESTAMPTZ,
    version        BIGINT      NOT NULL,
    CONSTRAINT push_device_pk PRIMARY KEY (id),
    CONSTRAINT push_device_token_uq UNIQUE (application_id, token),
    CONSTRAINT push_device_user_fk FOREIGN KEY (user_id) REFERENCES user_account (id),
    CONSTRAINT push_device_platform_ck CHECK (platform IN ('IOS', 'ANDROID')),
    CONSTRAINT push_device_application_ck CHECK (length(application_id) BETWEEN 1 AND 100),
    CONSTRAINT push_device_token_ck CHECK (length(token) BETWEEN 1 AND 4096),
    CONSTRAINT push_device_deactivated_ck CHECK (active = (deactivated_at IS NULL))
);

CREATE INDEX push_device_user_idx ON push_device (user_id);

-- Optional reminder preferences per external channel (decisions 49, 58). Mandatory transactional
-- notifications have no preference and cannot be turned off. No row means the defaults: push on,
-- SMS on (used only as a fallback for users without an active push device, decision 57).
CREATE TABLE notification_preference
(
    id            UUID        NOT NULL,
    user_id       UUID        NOT NULL,
    reminder_push BOOLEAN     NOT NULL,
    reminder_sms  BOOLEAN     NOT NULL,
    updated_at    TIMESTAMPTZ NOT NULL,
    version       BIGINT      NOT NULL,
    CONSTRAINT notification_preference_pk PRIMARY KEY (id),
    CONSTRAINT notification_preference_user_uq UNIQUE (user_id),
    CONSTRAINT notification_preference_user_fk FOREIGN KEY (user_id) REFERENCES user_account (id)
);

-- Stage 2 of the outbox (ADR-0014): one row per external send of a notification (a push per
-- active device, at most one SMS). Created by the listener in the notification's transaction,
-- sent by the delivery worker outside any transaction. Stores the user and a masked destination
-- only; the token or phone number is resolved at send time.
CREATE TABLE notification_delivery
(
    id                  UUID        NOT NULL,
    notification_id     UUID        NOT NULL,
    user_id             UUID        NOT NULL,
    channel             TEXT        NOT NULL,
    -- Push only. Set to NULL if the device is removed; the worker then skips the delivery.
    device_id           UUID,
    -- With ordered_at: an appointment's deliveries to one destination go out in history order.
    appointment_id      UUID,
    ordered_at          TIMESTAMPTZ NOT NULL,
    status              TEXT        NOT NULL,
    attempts            INT         NOT NULL,
    due_at              TIMESTAMPTZ NOT NULL,
    -- While SENDING: the claim, and when it may be taken over (crash, lost worker).
    lease_until         TIMESTAMPTZ,
    claim_id            UUID,
    destination_masked  TEXT,
    provider_message_id TEXT,
    -- A stable code (e.g. PROVIDER_ERROR, INVALID_TOKEN), never provider text with personal data.
    last_error          TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    finished_at         TIMESTAMPTZ,
    version             BIGINT      NOT NULL,
    CONSTRAINT notification_delivery_pk PRIMARY KEY (id),
    CONSTRAINT notification_delivery_notification_fk FOREIGN KEY (notification_id) REFERENCES notification (id),
    CONSTRAINT notification_delivery_user_fk FOREIGN KEY (user_id) REFERENCES user_account (id),
    CONSTRAINT notification_delivery_device_fk FOREIGN KEY (device_id) REFERENCES push_device (id) ON DELETE SET NULL,
    CONSTRAINT notification_delivery_appointment_fk FOREIGN KEY (appointment_id) REFERENCES appointment (id),
    CONSTRAINT notification_delivery_channel_ck CHECK (channel IN ('PUSH', 'SMS')),
    CONSTRAINT notification_delivery_status_ck CHECK (status IN
        ('PENDING', 'SENDING', 'SUBMITTED', 'DELIVERED', 'FAILED', 'SKIPPED')),
    CONSTRAINT notification_delivery_sms_device_ck CHECK (channel = 'PUSH' OR device_id IS NULL),
    CONSTRAINT notification_delivery_lease_ck CHECK (status <> 'SENDING' OR (lease_until IS NOT NULL AND claim_id IS NOT NULL)),
    CONSTRAINT notification_delivery_attempts_ck CHECK (attempts >= 0),
    CONSTRAINT notification_delivery_error_ck CHECK (last_error IS NULL OR length(last_error) <= 100)
);

-- A redelivered event creates nothing twice: one push per notification and device, one SMS per
-- notification.
CREATE UNIQUE INDEX notification_delivery_push_uq ON notification_delivery (notification_id, device_id)
    WHERE channel = 'PUSH';
CREATE UNIQUE INDEX notification_delivery_sms_uq ON notification_delivery (notification_id)
    WHERE channel = 'SMS';
-- The worker's claim: due pending rows and expired leases.
CREATE INDEX notification_delivery_due_idx ON notification_delivery (due_at) WHERE status = 'PENDING';
CREATE INDEX notification_delivery_lease_idx ON notification_delivery (lease_until) WHERE status = 'SENDING';
-- Ordering: an earlier unfinished delivery to the same destination holds back later ones.
CREATE INDEX notification_delivery_order_idx ON notification_delivery (appointment_id, user_id, channel, ordered_at)
    WHERE status IN ('PENDING', 'SENDING');
CREATE INDEX notification_delivery_notification_idx ON notification_delivery (notification_id);
CREATE INDEX notification_delivery_user_idx ON notification_delivery (user_id);
CREATE INDEX notification_delivery_device_idx ON notification_delivery (device_id) WHERE device_id IS NOT NULL;
CREATE INDEX notification_delivery_appointment_idx ON notification_delivery (appointment_id)
    WHERE appointment_id IS NOT NULL;
-- Retention (decision 65: delivery log 90 days).
CREATE INDEX notification_delivery_created_idx ON notification_delivery (created_at);

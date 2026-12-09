-- Phase 5 slice 9 (ADR-0011, ADR-0014): account messages go through the same outbox as
-- notifications: verification, password reset and phone codes, the duplicate registration notice,
-- and staff invitations. They have no in-app notification: message_kind and source_id (the
-- verification challenge, the user, or the invitation) name what to send, and the worker builds the
-- message and mints its code or token when it sends it. An invitation goes to an email address,
-- which may have no account yet, so it has no user.
ALTER TABLE notification_delivery
    ALTER COLUMN notification_id DROP NOT NULL,
    ALTER COLUMN user_id DROP NOT NULL,
    ADD COLUMN message_kind TEXT,
    ADD COLUMN source_id    UUID;

ALTER TABLE notification_delivery DROP CONSTRAINT notification_delivery_channel_ck;

ALTER TABLE notification_delivery
    ADD CONSTRAINT notification_delivery_channel_ck CHECK (channel IN ('PUSH', 'SMS', 'EMAIL')),
    ADD CONSTRAINT notification_delivery_message_kind_ck CHECK (message_kind IN
        ('EMAIL_VERIFICATION', 'PASSWORD_RESET', 'PHONE_VERIFICATION', 'DUPLICATE_REGISTRATION', 'STAFF_INVITATION')),
    -- Either a notification's delivery or an account message, never both.
    ADD CONSTRAINT notification_delivery_source_ck CHECK (
        (notification_id IS NULL) = (message_kind IS NOT NULL) AND (message_kind IS NULL) = (source_id IS NULL)),
    -- Only invitations may go to someone without an account.
    ADD CONSTRAINT notification_delivery_user_ck CHECK (user_id IS NOT NULL OR message_kind = 'STAFF_INVITATION'),
    -- Notifications go by push and SMS; account messages by email, phone codes by SMS.
    ADD CONSTRAINT notification_delivery_message_channel_ck CHECK (
        (message_kind IS NULL AND channel IN ('PUSH', 'SMS'))
        OR (message_kind = 'PHONE_VERIFICATION' AND channel = 'SMS')
        OR (message_kind IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET', 'DUPLICATE_REGISTRATION', 'STAFF_INVITATION')
            AND channel = 'EMAIL'));

-- A redelivered event creates nothing twice: one delivery per account message.
CREATE UNIQUE INDEX notification_delivery_message_uq ON notification_delivery (message_kind, source_id)
    WHERE message_kind IS NOT NULL;

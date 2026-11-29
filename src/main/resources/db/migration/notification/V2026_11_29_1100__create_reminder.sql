-- Customer reminders (ADR-0014 decisions 46, 60). One row per appointment and kind, reconciled from
-- the current appointment after every booking change, so it is right whatever order the events
-- arrive in. The send job checks the appointment again when the reminder is due.
CREATE TABLE reminder
(
    id              UUID        NOT NULL,
    appointment_id  UUID        NOT NULL,
    salon_id        UUID        NOT NULL,
    branch_id       UUID        NOT NULL,
    user_id         UUID        NOT NULL,
    kind            TEXT        NOT NULL,
    status          TEXT        NOT NULL,
    -- The start it was computed for; a reschedule computes it again.
    start_at        TIMESTAMPTZ NOT NULL,
    due_at          TIMESTAMPTZ,
    -- A stable code when CANCELLED or SKIPPED, e.g. NOT_CONFIRMED, BOOKED_LATE, START_CHANGED.
    reason          TEXT,
    notification_id UUID,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL,
    CONSTRAINT reminder_pk PRIMARY KEY (id),
    CONSTRAINT reminder_appointment_uq UNIQUE (appointment_id, kind),
    CONSTRAINT reminder_appointment_fk FOREIGN KEY (appointment_id) REFERENCES appointment (id),
    CONSTRAINT reminder_branch_fk FOREIGN KEY (salon_id, branch_id) REFERENCES branch (salon_id, id),
    CONSTRAINT reminder_user_fk FOREIGN KEY (user_id) REFERENCES user_account (id),
    CONSTRAINT reminder_notification_fk FOREIGN KEY (notification_id) REFERENCES notification (id),
    CONSTRAINT reminder_kind_ck CHECK (kind IN ('CUSTOMER_24H')),
    CONSTRAINT reminder_status_ck CHECK (status IN ('SCHEDULED', 'SENT', 'CANCELLED', 'SKIPPED')),
    CONSTRAINT reminder_scheduled_ck CHECK (status <> 'SCHEDULED' OR due_at IS NOT NULL),
    CONSTRAINT reminder_sent_ck CHECK (status <> 'SENT' OR notification_id IS NOT NULL),
    CONSTRAINT reminder_reason_ck CHECK (reason IS NULL OR length(reason) <= 100)
);

-- The send job: due scheduled reminders.
CREATE INDEX reminder_due_idx ON reminder (due_at) WHERE status = 'SCHEDULED';
CREATE INDEX reminder_branch_idx ON reminder (salon_id, branch_id);
CREATE INDEX reminder_user_idx ON reminder (user_id);
CREATE INDEX reminder_notification_idx ON reminder (notification_id) WHERE notification_id IS NOT NULL;

-- The reminder notification kind.
ALTER TABLE notification DROP CONSTRAINT notification_kind_ck;
ALTER TABLE notification ADD CONSTRAINT notification_kind_ck CHECK (kind IN (
    'BOOKING_REQUESTED', 'BOOKING_CONFIRMED', 'BOOKED_BY_SALON', 'BOOKING_REJECTED', 'BOOKING_EXPIRED',
    'CANCELLED_BY_YOU', 'CANCELLED_BY_SALON', 'RESCHEDULED_BY_YOU', 'RESCHEDULED_BY_SALON',
    'STAFF_NEW_APPOINTMENT', 'STAFF_APPOINTMENT_CANCELLED', 'STAFF_APPOINTMENT_RESCHEDULED',
    'STAFF_APPOINTMENT_REASSIGNED', 'DESK_CONFIRMATION_NEEDED', 'DESK_NEEDS_ATTENTION', 'APPOINTMENT_REMINDER'));

-- Staff outcome tasks (ADR-0014 decisions 52, 61): an appointment still CONFIRMED two hours after
-- its end needs its outcome (COMPLETED or NO_SHOW, ADR-0013 decision 33). The task is open until
-- the outcome is recorded. It exists also when the assigned staff member has no account (then
-- nobody is notified, but the branch's daily summary counts it).
CREATE TABLE staff_task
(
    id              UUID        NOT NULL,
    appointment_id  UUID        NOT NULL,
    salon_id        UUID        NOT NULL,
    branch_id       UUID        NOT NULL,
    staff_id        UUID        NOT NULL,
    -- The staff member's account when the task was created, if any.
    user_id         UUID,
    kind            TEXT        NOT NULL,
    status          TEXT        NOT NULL,
    start_at        TIMESTAMPTZ NOT NULL,
    end_at          TIMESTAMPTZ NOT NULL,
    notification_id UUID,
    created_at      TIMESTAMPTZ NOT NULL,
    closed_at       TIMESTAMPTZ,
    -- The outcome that closed it: COMPLETED or NO_SHOW.
    close_reason    TEXT,
    version         BIGINT      NOT NULL,
    CONSTRAINT staff_task_pk PRIMARY KEY (id),
    CONSTRAINT staff_task_appointment_uq UNIQUE (appointment_id, kind),
    CONSTRAINT staff_task_appointment_fk FOREIGN KEY (appointment_id) REFERENCES appointment (id),
    CONSTRAINT staff_task_branch_fk FOREIGN KEY (salon_id, branch_id) REFERENCES branch (salon_id, id),
    CONSTRAINT staff_task_staff_fk FOREIGN KEY (salon_id, staff_id) REFERENCES staff_member (salon_id, id),
    CONSTRAINT staff_task_user_fk FOREIGN KEY (user_id) REFERENCES user_account (id),
    CONSTRAINT staff_task_notification_fk FOREIGN KEY (notification_id) REFERENCES notification (id),
    CONSTRAINT staff_task_kind_ck CHECK (kind IN ('OUTCOME')),
    CONSTRAINT staff_task_status_ck CHECK (status IN ('OPEN', 'CLOSED')),
    CONSTRAINT staff_task_closed_ck CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL)),
    CONSTRAINT staff_task_reason_ck CHECK (close_reason IS NULL OR close_reason IN ('COMPLETED', 'NO_SHOW'))
);

-- The daily summary counts a branch's open tasks.
CREATE INDEX staff_task_open_branch_idx ON staff_task (salon_id, branch_id) WHERE status = 'OPEN';
CREATE INDEX staff_task_branch_idx ON staff_task (salon_id, branch_id);
CREATE INDEX staff_task_staff_idx ON staff_task (salon_id, staff_id);
CREATE INDEX staff_task_user_idx ON staff_task (user_id) WHERE user_id IS NOT NULL;
CREATE INDEX staff_task_notification_idx ON staff_task (notification_id) WHERE notification_id IS NOT NULL;

-- Notifications that count something (the daily summary: open outcome tasks of a branch).
ALTER TABLE notification ADD COLUMN item_count INT;
ALTER TABLE notification ADD CONSTRAINT notification_item_count_ck CHECK (item_count IS NULL OR item_count >= 0);

ALTER TABLE notification DROP CONSTRAINT notification_kind_ck;
ALTER TABLE notification ADD CONSTRAINT notification_kind_ck CHECK (kind IN (
    'BOOKING_REQUESTED', 'BOOKING_CONFIRMED', 'BOOKED_BY_SALON', 'BOOKING_REJECTED', 'BOOKING_EXPIRED',
    'CANCELLED_BY_YOU', 'CANCELLED_BY_SALON', 'RESCHEDULED_BY_YOU', 'RESCHEDULED_BY_SALON',
    'STAFF_NEW_APPOINTMENT', 'STAFF_APPOINTMENT_CANCELLED', 'STAFF_APPOINTMENT_RESCHEDULED',
    'STAFF_APPOINTMENT_REASSIGNED', 'DESK_CONFIRMATION_NEEDED', 'DESK_NEEDS_ATTENTION', 'APPOINTMENT_REMINDER',
    'STAFF_OUTCOME_NEEDED', 'DESK_OUTCOMES_SUMMARY'));

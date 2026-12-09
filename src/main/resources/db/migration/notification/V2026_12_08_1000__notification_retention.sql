-- Phase 5 slice 10: retention (ADR-0014 decision 65). In-app notifications are deleted after 12
-- months. Reminders and staff tasks that point at one are kept (decision 65 does not cover them):
-- the link is cleared instead. A sent reminder therefore no longer always has a notification.
ALTER TABLE reminder DROP CONSTRAINT reminder_notification_fk;
ALTER TABLE reminder ADD CONSTRAINT reminder_notification_fk FOREIGN KEY (notification_id)
    REFERENCES notification (id) ON DELETE SET NULL;
ALTER TABLE reminder DROP CONSTRAINT reminder_sent_ck;

ALTER TABLE staff_task DROP CONSTRAINT staff_task_notification_fk;
ALTER TABLE staff_task ADD CONSTRAINT staff_task_notification_fk FOREIGN KEY (notification_id)
    REFERENCES notification (id) ON DELETE SET NULL;

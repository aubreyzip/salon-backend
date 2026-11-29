-- Staff outcome tasks (ADR-0014 decision 52): the notification module pages through confirmed
-- appointments that have ended, by end time (booking.AppointmentStates.findAwaitingOutcome).
CREATE INDEX appointment_confirmed_end_idx ON appointment (end_at, id) WHERE status = 'CONFIRMED';

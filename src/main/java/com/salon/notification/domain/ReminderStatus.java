package com.salon.notification.domain;

/** A reminder's state (ADR-0014, reminders). */
public enum ReminderStatus {

	/** Waiting for its due time. */
	SCHEDULED,

	/** Its notification was created. */
	SENT,

	/** The appointment is no longer confirmed (cancelled, rejected, expired, still pending). */
	CANCELLED,

	/** Not sent although the appointment is confirmed (booked late, start changed, account inactive). */
	SKIPPED

}

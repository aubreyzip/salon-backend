package com.salon.booking;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Read access to an appointment's current state, for consumers that must act on the present
 * rather than on a past change: customer reminders (ADR-0014 decision 46, "what may be read as
 * current state"). Messages about a change are built from {@link AppointmentHistory} instead.
 */
public interface AppointmentStates {

	Optional<Current> find(UUID appointmentId);

	/**
	 * @param status e.g. {@code CONFIRMED}, {@code CANCELLED}
	 * @param customerUserId the account-linked customer, {@code null} for walk-in clients
	 * @param lastScheduledAt when it was booked, confirmed or last rescheduled: the moment the
	 * customer last learned its time
	 */
	record Current(UUID id, UUID salonId, UUID branchId, UUID customerUserId, String status, Instant startAt,
			Instant lastScheduledAt) {
	}

}

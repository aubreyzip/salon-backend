package com.salon.booking;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read access to appointments' current state, for consumers that must act on the present rather
 * than on a past change: customer reminders and staff outcome tasks (ADR-0014 decisions 46, 52,
 * "what may be read as current state"). Messages about a change are built from {@link AppointmentHistory} instead.
 */
public interface AppointmentStates {

	Optional<Current> find(UUID appointmentId);

	/**
	 * {@code CONFIRMED} appointments (no outcome recorded, ADR-0013 decision 33) that ended after
	 * {@code endedAfter} and at or before {@code endedBefore}, by end time. Page with the last
	 * result's end and id ({@code afterEnd}, {@code afterId}; {@code null} for the first page).
	 */
	List<AwaitingOutcome> findAwaitingOutcome(Instant endedAfter, Instant endedBefore, Instant afterEnd, UUID afterId,
			int limit);

	/**
	 * @param status e.g. {@code CONFIRMED}, {@code CANCELLED}
	 * @param customerUserId the account-linked customer, {@code null} for walk-in clients
	 * @param lastScheduledAt when it was booked, confirmed or last rescheduled: the moment the
	 * customer last learned its time
	 */
	record Current(UUID id, UUID salonId, UUID branchId, UUID customerUserId, String status, Instant startAt,
			Instant lastScheduledAt) {
	}

	/** A confirmed appointment that has ended, with the staff member it is assigned to. */
	record AwaitingOutcome(UUID id, UUID salonId, UUID branchId, UUID staffId, Instant startAt, Instant endAt) {
	}

}

package com.salon.notification.application;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import com.salon.booking.AppointmentEvent;
import com.salon.notification.domain.NotificationKind;

/**
 * Which external channels a notification uses, and when (ADR-0014 decisions 45, 46, 50, 57, 59,
 * 60, 68), as pure functions.
 * <ul>
 * <li>Appointment changes are pushed to each active device of their recipient, immediately (59).</li>
 * <li>SMS only for the customer cases of decision 57: always when the salon cancels or reschedules;
 * as a fallback, for customers without an active push device, when a request is confirmed by the
 * salon, rejected or expired, and when the salon books for the customer (68). Never for
 * confirmations of the customer's own actions (67), nor for staff and desk notifications.</li>
 * <li>Quiet hours (50): messages are sent between 09:00 and 21:00 branch time, both included. An
 * SMS during quiet hours goes out immediately only if the appointment starts before 12:00 on the
 * coming morning, otherwise at 09:00 (59).</li>
 * <li>Reminders: 24 hours before the start, moved out of quiet hours (46, 60).</li>
 * </ul>
 */
final class DeliveryRules {

	/** When a notification goes out by SMS (decision 57). */
	enum Sms {

		NONE,

		/** In addition to push. */
		ALWAYS,

		/** Only if the recipient has no active push device. */
		FALLBACK

	}

	static final LocalTime DAY_STARTS = LocalTime.of(9, 0);

	/** The last allowed time (decision 60: "21:00 the evening before"). */
	static final LocalTime DAY_ENDS = LocalTime.of(21, 0);

	/** During quiet hours, appointments starting before this time on the coming morning are urgent. */
	static final LocalTime URGENT_UNTIL = LocalTime.of(12, 0);

	static final Duration REMINDER_AHEAD = Duration.ofHours(24);

	private DeliveryRules() {
	}

	static Sms sms(AppointmentEvent event, NotificationKind kind) {
		return switch (kind) {
			case CANCELLED_BY_SALON, RESCHEDULED_BY_SALON -> Sms.ALWAYS;
			case BOOKING_REJECTED, BOOKING_EXPIRED, BOOKED_BY_SALON -> Sms.FALLBACK;
			// A request the salon confirmed; an immediate confirmation answers the customer's own booking (67).
			case BOOKING_CONFIRMED -> event instanceof AppointmentEvent.Confirmed ? Sms.FALLBACK : Sms.NONE;
			default -> Sms.NONE;
		};
	}

	static boolean sendsSms(Sms rule, boolean hasActivePushDevice) {
		return rule == Sms.ALWAYS || (rule == Sms.FALLBACK && !hasActivePushDevice);
	}

	static boolean isQuiet(Instant instant, ZoneId zone) {
		LocalTime time = instant.atZone(zone).toLocalTime();
		return time.isBefore(DAY_STARTS) || time.isAfter(DAY_ENDS);
	}

	/** Now, or the 09:00 that ends the current quiet hours. */
	static Instant nextAllowed(Instant now, ZoneId zone) {
		if (!isQuiet(now, zone)) {
			return now;
		}
		return morningAfter(now, zone).atTime(DAY_STARTS).atZone(zone).toInstant();
	}

	/**
	 * @param appointmentStart the start that makes it urgent: for reschedules the earlier of the old
	 * and the new start, since the customer may still come at the old time
	 */
	static Instant smsDueAt(Instant now, Instant appointmentStart, ZoneId zone) {
		if (!isQuiet(now, zone)) {
			return now;
		}
		Instant urgentUntil = morningAfter(now, zone).atTime(URGENT_UNTIL).atZone(zone).toInstant();
		if (appointmentStart != null && appointmentStart.isBefore(urgentUntil)) {
			return now;
		}
		return nextAllowed(now, zone);
	}

	/**
	 * When the reminder of a confirmed appointment is due (decisions 46, 60): 24 hours before the
	 * start; inside quiet hours, the last allowed time before that (21:00), or, if that is earlier
	 * than the booking, the first allowed time after it (09:00).
	 * @param scheduledAt when the appointment was booked, confirmed or last rescheduled
	 * @return empty when that was less than 24 hours before the start: no reminder
	 */
	static Optional<Instant> reminderDue(Instant start, Instant scheduledAt, ZoneId zone) {
		Instant due = start.minus(REMINDER_AHEAD);
		if (scheduledAt.isAfter(due)) {
			return Optional.empty();
		}
		if (!isQuiet(due, zone)) {
			return Optional.of(due);
		}
		LocalDate morning = morningAfter(due, zone);
		Instant eveningBefore = morning.minusDays(1).atTime(DAY_ENDS).atZone(zone).toInstant();
		if (!eveningBefore.isBefore(scheduledAt)) {
			return Optional.of(eveningBefore);
		}
		return Optional.of(morning.atTime(DAY_STARTS).atZone(zone).toInstant());
	}

	/** The earlier of the two starts; either may be {@code null}. */
	static Instant urgencyStart(Instant startAt, Instant previousStartAt) {
		if (startAt == null || previousStartAt == null) {
			return startAt == null ? previousStartAt : startAt;
		}
		return startAt.isBefore(previousStartAt) ? startAt : previousStartAt;
	}

	/** The date whose 09:00 ends the quiet hours an instant falls in (the same date after midnight). */
	private static LocalDate morningAfter(Instant quiet, ZoneId zone) {
		ZonedDateTime local = quiet.atZone(zone);
		return local.toLocalTime().isBefore(DAY_STARTS) ? local.toLocalDate() : local.toLocalDate().plusDays(1);
	}

}

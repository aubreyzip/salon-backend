package com.salon.notification.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import com.salon.booking.AppointmentEvent;
import com.salon.notification.domain.NotificationKind;

/**
 * Which external channels a notification uses, and when (ADR-0014 decisions 45, 50, 57, 59), as
 * pure functions.
 * <ul>
 * <li>Every notification is pushed to each active device of its recipient, immediately (59).</li>
 * <li>SMS only for the customer cases of decision 57: always when the salon cancels or reschedules;
 * as a fallback, for customers without an active push device, when a request is confirmed by the
 * salon, rejected or expired. Never for confirmations of the customer's own actions, nor for staff
 * and desk notifications.</li>
 * <li>Quiet hours (50, 59): an SMS is sent between 09:00 and 21:00 branch time; during quiet hours
 * immediately only if the appointment starts before 12:00 on the coming morning, otherwise at 09:00.</li>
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

	static final LocalTime DAY_ENDS = LocalTime.of(21, 0);

	/** During quiet hours, appointments starting before this time on the coming morning are urgent. */
	static final LocalTime URGENT_UNTIL = LocalTime.of(12, 0);

	private DeliveryRules() {
	}

	static Sms sms(AppointmentEvent event, NotificationKind kind) {
		return switch (kind) {
			case CANCELLED_BY_SALON, RESCHEDULED_BY_SALON -> Sms.ALWAYS;
			case BOOKING_REJECTED, BOOKING_EXPIRED -> Sms.FALLBACK;
			// A request the salon confirmed; an immediate confirmation answers the customer's own booking.
			case BOOKING_CONFIRMED -> event instanceof AppointmentEvent.Confirmed ? Sms.FALLBACK : Sms.NONE;
			default -> Sms.NONE;
		};
	}

	static boolean sendsSms(Sms rule, boolean hasActivePushDevice) {
		return rule == Sms.ALWAYS || (rule == Sms.FALLBACK && !hasActivePushDevice);
	}

	/**
	 * @param appointmentStart the start that makes it urgent: for reschedules the earlier of the old
	 * and the new start, since the customer may still come at the old time
	 */
	static Instant smsDueAt(Instant now, Instant appointmentStart, ZoneId zone) {
		ZonedDateTime local = now.atZone(zone);
		LocalTime time = local.toLocalTime();
		if (!time.isBefore(DAY_STARTS) && time.isBefore(DAY_ENDS)) {
			return now;
		}
		LocalDate morning = time.isBefore(DAY_STARTS) ? local.toLocalDate() : local.toLocalDate().plusDays(1);
		Instant urgentUntil = morning.atTime(URGENT_UNTIL).atZone(zone).toInstant();
		if (appointmentStart != null && appointmentStart.isBefore(urgentUntil)) {
			return now;
		}
		return morning.atTime(DAY_STARTS).atZone(zone).toInstant();
	}

	/** The earlier of the two starts; either may be {@code null}. */
	static Instant urgencyStart(Instant startAt, Instant previousStartAt) {
		if (startAt == null || previousStartAt == null) {
			return startAt == null ? previousStartAt : startAt;
		}
		return startAt.isBefore(previousStartAt) ? startAt : previousStartAt;
	}

}

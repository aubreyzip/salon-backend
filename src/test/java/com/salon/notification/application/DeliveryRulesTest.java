package com.salon.notification.application;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.UUID;

import com.salon.booking.AppointmentEvent;
import com.salon.notification.application.DeliveryRules.Sms;
import com.salon.notification.domain.NotificationKind;
import org.junit.jupiter.api.Test;

import static com.salon.notification.domain.NotificationKind.BOOKED_BY_SALON;
import static com.salon.notification.domain.NotificationKind.BOOKING_CONFIRMED;
import static com.salon.notification.domain.NotificationKind.BOOKING_EXPIRED;
import static com.salon.notification.domain.NotificationKind.BOOKING_REJECTED;
import static com.salon.notification.domain.NotificationKind.CANCELLED_BY_SALON;
import static com.salon.notification.domain.NotificationKind.RESCHEDULED_BY_SALON;
import static org.assertj.core.api.Assertions.assertThat;

/** SMS cases (ADR-0014 decision 57) and quiet hours (decisions 50, 59). */
class DeliveryRulesTest {

	private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

	private static final UUID ID = UUID.randomUUID();

	private final AppointmentEvent booked = new AppointmentEvent.Booked(ID, ID, ID, ID, ID);

	private final AppointmentEvent confirmed = new AppointmentEvent.Confirmed(ID, ID, ID, ID, ID);

	@Test
	void salonCancellationsAndReschedulesAlwaysGoBySms() {
		assertThat(DeliveryRules.sms(booked, CANCELLED_BY_SALON)).isEqualTo(Sms.ALWAYS);
		assertThat(DeliveryRules.sms(booked, RESCHEDULED_BY_SALON)).isEqualTo(Sms.ALWAYS);
		assertThat(DeliveryRules.sendsSms(Sms.ALWAYS, true)).isTrue();
	}

	@Test
	void outcomesOfARequestFallBackToSmsWithoutAPushDevice() {
		assertThat(DeliveryRules.sms(confirmed, BOOKING_CONFIRMED)).isEqualTo(Sms.FALLBACK);
		// Decision 68: the customer may not know about a booking the salon made for them.
		assertThat(DeliveryRules.sms(booked, BOOKED_BY_SALON)).isEqualTo(Sms.FALLBACK);
		assertThat(DeliveryRules.sms(booked, BOOKING_REJECTED)).isEqualTo(Sms.FALLBACK);
		assertThat(DeliveryRules.sms(booked, BOOKING_EXPIRED)).isEqualTo(Sms.FALLBACK);
		assertThat(DeliveryRules.sendsSms(Sms.FALLBACK, false)).isTrue();
		assertThat(DeliveryRules.sendsSms(Sms.FALLBACK, true)).isFalse();
	}

	@Test
	void ownActionsStaffAndDeskNeverGoBySms() {
		// Confirmed immediately: the answer to the customer's own booking.
		assertThat(DeliveryRules.sms(booked, BOOKING_CONFIRMED)).isEqualTo(Sms.NONE);
		EnumSet<NotificationKind> others = EnumSet.complementOf(EnumSet.of(CANCELLED_BY_SALON, RESCHEDULED_BY_SALON,
				BOOKING_CONFIRMED, BOOKING_REJECTED, BOOKING_EXPIRED, BOOKED_BY_SALON));
		for (NotificationKind kind : others) {
			assertThat(DeliveryRules.sms(confirmed, kind)).as(kind.name()).isEqualTo(Sms.NONE);
		}
		assertThat(DeliveryRules.sendsSms(Sms.NONE, false)).isFalse();
	}

	@Test
	void smsDuringTheDayGoesOutImmediately() {
		Instant nine = local("2026-12-01T09:00");
		// Decision 60's example: 21:00 is the last allowed time.
		Instant lastMinute = local("2026-12-01T21:00");
		assertThat(DeliveryRules.smsDueAt(nine, local("2026-12-10T10:00"), ISTANBUL)).isEqualTo(nine);
		assertThat(DeliveryRules.smsDueAt(lastMinute, local("2026-12-10T10:00"), ISTANBUL)).isEqualTo(lastMinute);
	}

	@Test
	void smsAtNightWaitsUntilNineUnlessTheAppointmentIsBeforeNoonNextMorning() {
		Instant evening = local("2026-12-01T21:01");
		assertThat(DeliveryRules.smsDueAt(evening, local("2026-12-02T11:59"), ISTANBUL)).isEqualTo(evening);
		assertThat(DeliveryRules.smsDueAt(evening, local("2026-12-02T12:00"), ISTANBUL))
			.isEqualTo(local("2026-12-02T09:00"));

		// After midnight, the coming morning is the same date.
		Instant night = local("2026-12-02T02:30");
		assertThat(DeliveryRules.smsDueAt(night, local("2026-12-02T10:00"), ISTANBUL)).isEqualTo(night);
		assertThat(DeliveryRules.smsDueAt(night, local("2026-12-02T14:00"), ISTANBUL))
			.isEqualTo(local("2026-12-02T09:00"));
	}

	@Test
	void quietHoursFollowTheBranchTimeZone() {
		ZoneId berlin = ZoneId.of("Europe/Berlin");
		// 22:30 in İstanbul (UTC+3) is 20:30 in Berlin (UTC+1 in December): still daytime there.
		Instant now = local("2026-12-01T20:30").plusSeconds(2 * 3600);
		assertThat(DeliveryRules.smsDueAt(now, local("2026-12-10T10:00"), berlin)).isEqualTo(now);
		assertThat(DeliveryRules.smsDueAt(now, local("2026-12-10T10:00"), ISTANBUL))
			.isEqualTo(local("2026-12-02T09:00"));
	}

	@Test
	void urgencyCountsTheEarlierOfTheOldAndNewStart() {
		Instant old = local("2026-12-02T10:00");
		Instant moved = local("2026-12-09T10:00");
		assertThat(DeliveryRules.urgencyStart(moved, old)).isEqualTo(old);
		assertThat(DeliveryRules.urgencyStart(old, moved)).isEqualTo(old);
		assertThat(DeliveryRules.urgencyStart(moved, null)).isEqualTo(moved);
	}

	@Test
	void aReminderIsDue24HoursBeforeTheStart() {
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T14:00"), local("2026-12-01T10:00"), ISTANBUL))
			.contains(local("2026-12-04T14:00"));
	}

	@Test
	void noReminderWhenBookedOrLastScheduledLessThan24HoursAhead() {
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T14:00"), local("2026-12-04T14:01"), ISTANBUL)).isEmpty();
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T14:00"), local("2026-12-04T14:00"), ISTANBUL))
			.contains(local("2026-12-04T14:00"));
	}

	@Test
	void aReminderDueInQuietHoursMovesToTheEveningBefore() {
		// Due 08:00 (quiet): the last allowed time before it is 21:00 the evening before (decision 60).
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T08:00"), local("2026-12-01T10:00"), ISTANBUL))
			.contains(local("2026-12-03T21:00"));
		// Due 22:30 (quiet): 21:00 the same evening.
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T22:30"), local("2026-12-01T10:00"), ISTANBUL))
			.contains(local("2026-12-04T21:00"));
	}

	@Test
	void aReminderThatWouldMoveBeforeTheBookingGoesOutAtNineInstead() {
		// Booked 07:00 for 08:00 the next day: 21:00 the evening before is earlier than the booking.
		assertThat(DeliveryRules.reminderDue(local("2026-12-05T08:00"), local("2026-12-04T07:00"), ISTANBUL))
			.contains(local("2026-12-04T09:00"));
	}

	@Test
	void outsideQuietHoursSendsNowAndInsideTheNextNine() {
		assertThat(DeliveryRules.nextAllowed(local("2026-12-01T15:00"), ISTANBUL)).isEqualTo(local("2026-12-01T15:00"));
		assertThat(DeliveryRules.nextAllowed(local("2026-12-01T23:00"), ISTANBUL)).isEqualTo(local("2026-12-02T09:00"));
		assertThat(DeliveryRules.nextAllowed(local("2026-12-02T03:00"), ISTANBUL)).isEqualTo(local("2026-12-02T09:00"));
	}

	private static Instant local(String dateTime) {
		return LocalDateTime.parse(dateTime).atZone(ISTANBUL).toInstant();
	}

}

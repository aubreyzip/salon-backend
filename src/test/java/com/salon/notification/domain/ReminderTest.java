package com.salon.notification.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** Reconciliation transitions of a customer reminder (ADR-0014 decision 46). */
class ReminderTest {

	private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

	private static final Instant START = Instant.parse("2026-12-05T11:00:00Z");

	private static final Instant LATER = START.plus(Duration.ofDays(2));

	private final Reminder reminder = new Reminder(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
			UUID.randomUUID(), ReminderKind.CUSTOMER_24H, NOW);

	@Test
	void reconcilingTheSameStartAgainChangesNothing() {
		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);
		reminder.sent(UUID.randomUUID(), NOW);

		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);

		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SENT);
	}

	@Test
	void aRescheduleSchedulesItAgainEvenAfterItWasSent() {
		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);
		reminder.sent(UUID.randomUUID(), NOW);

		reminder.schedule(LATER, LATER.minus(Duration.ofDays(1)), NOW);

		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SCHEDULED);
		assertThat(reminder.getStartAt()).isEqualTo(LATER);
		assertThat(reminder.getDueAt()).isEqualTo(LATER.minus(Duration.ofDays(1)));
		assertThat(reminder.getNotificationId()).isNull();
	}

	@Test
	void aCancelledReminderIsScheduledWhenTheRequestIsConfirmed() {
		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);
		reminder.cancel(START, "PENDING", NOW);
		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.CANCELLED);
		assertThat(reminder.getDueAt()).isNull();

		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);

		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SCHEDULED);
		assertThat(reminder.getReason()).isNull();
	}

	@Test
	void confirmedTooLateItIsSkippedForThatStart() {
		reminder.cancel(START, "PENDING", NOW);

		reminder.skipFor(START, "BOOKED_LATE", NOW);

		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SKIPPED);
		assertThat(reminder.getReason()).isEqualTo("BOOKED_LATE");
	}

	@Test
	void aSentReminderStaysSentWhenTheAppointmentIsCancelled() {
		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);
		reminder.sent(UUID.randomUUID(), NOW);

		reminder.cancel(START, "CANCELLED", NOW);

		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SENT);
	}

	@Test
	void onlyAScheduledReminderCanBeSentOrSkipped() {
		reminder.schedule(START, START.minus(Duration.ofDays(1)), NOW);
		reminder.cancel(START, "CANCELLED", NOW);

		assertThatIllegalStateException().isThrownBy(() -> reminder.sent(UUID.randomUUID(), NOW));
		assertThatIllegalStateException().isThrownBy(() -> reminder.skip("STARTED", NOW));
	}

}

package com.salon.notification.application;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

import com.salon.booking.AppointmentEvent;
import com.salon.booking.AppointmentStates;
import com.salon.notification.domain.Reminder;
import com.salon.notification.domain.ReminderKind;
import com.salon.notification.domain.ReminderRepository;
import com.salon.salons.BranchInfo;
import com.salon.salons.SalonDirectory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Keeps the customer reminder of an appointment in line with the appointment (ADR-0014 decision
 * 46, "Reminders"). After every booking, confirmation, reschedule, cancellation, rejection and
 * expiry it reconciles the reminder from the <b>current</b> appointment, not from the event, so the
 * result is right whatever order the events are handled in:
 * <ul>
 * <li>confirmed, with an account-linked customer, booked, confirmed or last rescheduled at least 24
 * hours ahead: scheduled 24 hours before the start, out of quiet hours (decision 60);</li>
 * <li>confirmed, but less than 24 hours ahead: skipped for this start;</li>
 * <li>otherwise (pending, cancelled, rejected, expired): cancelled, if one exists.</li>
 * </ul>
 * Reconciliations of one appointment are serialized with a transaction-scoped advisory lock.
 */
@Component
class ReminderReconciliation {

	private final AppointmentStates appointments;

	private final ReminderRepository reminders;

	private final SalonDirectory salons;

	private final JdbcClient jdbc;

	private final Clock clock;

	ReminderReconciliation(AppointmentStates appointments, ReminderRepository reminders, SalonDirectory salons,
			JdbcClient jdbc, Clock clock) {
		this.appointments = appointments;
		this.reminders = reminders;
		this.salons = salons;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@ApplicationModuleListener
	void on(AppointmentEvent event) {
		if (event instanceof AppointmentEvent.Booked || event instanceof AppointmentEvent.Confirmed
				|| event instanceof AppointmentEvent.Rescheduled || event instanceof AppointmentEvent.Cancelled
				|| event instanceof AppointmentEvent.Rejected || event instanceof AppointmentEvent.Expired) {
			reconcile(event.appointmentId());
		}
	}

	void reconcile(UUID appointmentId) {
		jdbc.sql("SELECT pg_advisory_xact_lock(:key)")
			.param("key", appointmentId.getMostSignificantBits() ^ appointmentId.getLeastSignificantBits())
			.query((rs, row) -> row)
			.list();
		Optional<AppointmentStates.Current> found = appointments.find(appointmentId);
		if (found.isEmpty() || found.get().customerUserId() == null) {
			// Walk-in clients get no automated notifications (decision 47).
			return;
		}
		AppointmentStates.Current current = found.get();
		Instant now = clock.instant();
		Optional<Reminder> existing = reminders.findByAppointmentIdAndKind(appointmentId, ReminderKind.CUSTOMER_24H);
		if (!"CONFIRMED".equals(current.status())) {
			existing.ifPresent(reminder -> reminder.cancel(current.startAt(), current.status(), now));
			return;
		}
		Reminder reminder = existing.orElseGet(() -> new Reminder(appointmentId, current.salonId(), current.branchId(),
				current.customerUserId(), ReminderKind.CUSTOMER_24H, now));
		DeliveryRules.reminderDue(current.startAt(), current.lastScheduledAt(), zone(current))
			.ifPresentOrElse(due -> reminder.schedule(current.startAt(), due, now),
					() -> reminder.skipFor(current.startAt(), "BOOKED_LATE", now));
		reminders.save(reminder);
	}

	private ZoneId zone(AppointmentStates.Current current) {
		return salons.findBranch(current.salonId(), current.branchId())
			.map(BranchInfo::timeZone)
			.orElse(NotificationTexts.DEFAULT_ZONE);
	}

}

package com.salon.notification.application;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.salon.booking.AppointmentStates;
import com.salon.identity.UserDirectory;
import com.salon.identity.UserSummary;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationKind;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.Reminder;
import com.salon.notification.domain.ReminderRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends due customer reminders (ADR-0014 decision 46). Checks the appointment again at send time,
 * because a reminder is about the present: it goes out only if the appointment is still
 * {@code CONFIRMED}, its start is the one the reminder was computed for and still ahead, and the
 * account is active. Otherwise the reminder is skipped (a reschedule reconciles it again).
 * <p>
 * Sending creates the in-app notification and its deliveries per the user's reminder preferences
 * ({@link DeliveryPlanner#planReminder}); the delivery worker sends them. Due reminders are claimed
 * {@code FOR UPDATE SKIP LOCKED}, so several instances never send one twice. Scheduling is in
 * {@code NotificationScheduler}; tests call {@link #sendDue()} directly.
 */
@Service
public class ReminderJobs {

	static final int BATCH_SIZE = 50;

	private final ReminderRepository reminders;

	private final AppointmentStates appointments;

	private final UserDirectory users;

	private final NotificationRepository notifications;

	private final MyNotificationPreferences preferences;

	private final DeliveryPlanner planner;

	private final JdbcClient jdbc;

	private final TransactionTemplate transactions;

	private final Clock clock;

	ReminderJobs(ReminderRepository reminders, AppointmentStates appointments, UserDirectory users,
			NotificationRepository notifications, MyNotificationPreferences preferences, DeliveryPlanner planner,
			JdbcClient jdbc, PlatformTransactionManager transactionManager, Clock clock) {
		this.reminders = reminders;
		this.appointments = appointments;
		this.users = users;
		this.notifications = notifications;
		this.preferences = preferences;
		this.planner = planner;
		this.jdbc = jdbc;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	/** @return how many due reminders were handled (sent or skipped) */
	public int sendDue() {
		int total = 0;
		int handled;
		do {
			Integer batch = transactions.execute(status -> sendBatch());
			handled = batch == null ? 0 : batch;
			total += handled;
		}
		while (handled == BATCH_SIZE);
		return total;
	}

	private int sendBatch() {
		Instant now = clock.instant();
		List<UUID> due = jdbc.sql("""
				SELECT id FROM reminder
				WHERE status = 'SCHEDULED' AND due_at <= :now
				ORDER BY due_at
				LIMIT :limit
				FOR UPDATE SKIP LOCKED
				""").param("now", Timestamp.from(now)).param("limit", BATCH_SIZE).query(UUID.class).list();
		for (Reminder reminder : reminders.findAllById(due)) {
			send(reminder, now);
		}
		return due.size();
	}

	private void send(Reminder reminder, Instant now) {
		Optional<AppointmentStates.Current> current = appointments.find(reminder.getAppointmentId());
		if (current.isEmpty() || !"CONFIRMED".equals(current.get().status())) {
			reminder.skip(current.map(AppointmentStates.Current::status).orElse("NOT_FOUND"), now);
			return;
		}
		if (!current.get().startAt().truncatedTo(ChronoUnit.MICROS).equals(reminder.getStartAt())) {
			reminder.skip("START_CHANGED", now);
			return;
		}
		if (!reminder.getStartAt().isAfter(now)) {
			reminder.skip("STARTED", now);
			return;
		}
		if (users.find(reminder.getUserId()).filter(UserSummary::active).isEmpty()) {
			reminder.skip("ACCOUNT_INACTIVE", now);
			return;
		}
		// One notification per reminder and start, also if this run is repeated.
		UUID source = UUID.nameUUIDFromBytes(
				("reminder:" + reminder.getId() + ":" + reminder.getStartAt()).getBytes(StandardCharsets.UTF_8));
		Notification notification = notifications.findBySourceId(source)
			.stream()
			.findFirst()
			.orElseGet(() -> {
				Notification created = notifications.save(Notification.forAppointment(reminder.getUserId(),
						NotificationKind.APPOINTMENT_REMINDER, source, reminder.getSalonId(), reminder.getBranchId(),
						reminder.getAppointmentId(), reminder.getStartAt(), null, null, now));
				planner.planReminder(created, preferences.reminders(reminder.getUserId()), now);
				return created;
			});
		reminder.sent(notification.getId(), now);
	}

}

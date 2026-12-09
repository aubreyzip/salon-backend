package com.salon.notification;

import java.util.UUID;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.TestOutbox;
import com.salon.notification.application.ReminderJobs;
import com.salon.notification.application.RetentionJobs;
import com.salon.notification.application.StaffTasks;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.Reminder;
import com.salon.notification.domain.ReminderKind;
import com.salon.notification.domain.ReminderRepository;
import com.salon.notification.domain.ReminderStatus;
import com.salon.notification.domain.StaffTask;
import com.salon.notification.domain.StaffTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Retention (ADR-0014 decision 65, KVKK): in-app notifications are kept 12 months, the delivery log
 * 90 days, completed event publications 7 days.
 */
@IntegrationTest
class RetentionIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	TestOutbox outbox;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	RetentionJobs retention;

	@Autowired
	ReminderJobs reminderJobs;

	@Autowired
	StaffTasks staffTasks;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	ReminderRepository reminders;

	@Autowired
	StaffTaskRepository tasks;

	private BookableSalon salon;

	private UUID cut;

	private UUID ayse;

	private TestUser customer;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Saklama Salonu");
		// Bookings are confirmed at once, so they get reminders and outcome tasks.
		salon.bookingPolicy(true, 60, 120, 120);
		cut = salon.service("Cut", 60);
		TestUser ayseUser = api.signUp("Ayşe");
		ayse = salon.member("STAFF", ayseUser, salon.branchId);
		salon.skills(ayse, cut);
		salon.workingHours(ayse, salon.branchId, "10:00", "16:00");
		customer = api.signUpCustomer("Retained Customer");
		api.put(customer.accessToken(), "/api/v1/me/devices", """
				{"applicationId": "com.salon.test", "platform": "ANDROID", "token": "tok-rt-%s"}
				""".formatted(UUID.randomUUID())).andExpect(status().isOk());
	}

	@Test
	void notificationsAreKeptForTwelveMonthsAndTheDeliveryLogForNinetyDays() throws Exception {
		UUID old = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		UUID middle = salon.booked(customer, ayse, at(DAY, "12:00"), cut);
		UUID recent = salon.booked(customer, ayse, at(DAY, "14:00"), cut);
		outbox.awaitListeners();
		age(old, "12 months 1 day");
		age(middle, "100 days");
		// The phone code sent when the customer signed up: an account message in the delivery log.
		jdbc.update("UPDATE notification_delivery SET created_at = now() - interval '91 days' "
				+ "WHERE user_id = ? AND message_kind IS NOT NULL", customer.id());

		retention.purge();

		assertThat(notificationCount(old)).isZero();
		assertThat(notificationCount(middle)).isOne();
		assertThat(notificationCount(recent)).isOne();
		assertThat(deliveryCount(old)).isZero();
		assertThat(deliveryCount(middle)).isZero();
		assertThat(deliveryCount(recent)).isOne();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_delivery "
				+ "WHERE user_id = ? AND message_kind IS NOT NULL", Long.class, customer.id()))
			.isZero();
	}

	@Test
	void aPurgedNotificationLeavesItsReminderAndTaskInPlace() throws Exception {
		UUID ended = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		UUID reminded = salon.booked(customer, ayse, at(DAY, "12:00"), cut);
		outbox.awaitListeners();
		jdbc.update("UPDATE reminder SET due_at = now() - interval '1 second' WHERE appointment_id = ?", reminded);
		reminderJobs.sendDue();
		jdbc.update("""
				UPDATE appointment SET start_at = now() - interval '4 hours', end_at = now() - interval '3 hours',
				    block_end_at = now() - interval '3 hours'
				WHERE id = ?
				""", ended);
		staffTasks.createDueTasks();
		Reminder sent = reminders.findByAppointmentIdAndKind(reminded, ReminderKind.CUSTOMER_24H).orElseThrow();
		StaffTask task = tasks.findByAppointmentId(ended).orElseThrow();
		assertThat(sent.getNotificationId()).isNotNull();
		assertThat(task.getNotificationId()).isNotNull();
		age(reminded, "13 months");
		age(ended, "13 months");

		retention.purge();

		assertThat(notifications.existsById(sent.getNotificationId())).isFalse();
		assertThat(notifications.existsById(task.getNotificationId())).isFalse();
		Reminder kept = reminders.findById(sent.getId()).orElseThrow();
		assertThat(kept.getStatus()).isEqualTo(ReminderStatus.SENT);
		assertThat(kept.getNotificationId()).isNull();
		assertThat(tasks.findById(task.getId()).orElseThrow().getNotificationId()).isNull();
	}

	@Test
	void completedEventPublicationsAreKeptForSevenDays() {
		String listener = "retention-test-" + UUID.randomUUID();
		UUID expired = publication(listener, "8 days", true);
		UUID kept = publication(listener, "6 days", true);
		UUID failed = publication(listener, "30 days", false);
		try {
			retention.purge();

			assertThat(jdbc.queryForList("SELECT id FROM event_publication WHERE listener_id = ?", UUID.class,
					listener))
				.containsExactlyInAnyOrder(kept, failed)
				.doesNotContain(expired);
		}
		finally {
			// Other tests wait until no publication is incomplete.
			jdbc.update("DELETE FROM event_publication WHERE listener_id = ?", listener);
		}
	}

	/** Moves an appointment's notifications and their deliveries into the past. */
	private void age(UUID appointmentId, String interval) {
		jdbc.update("UPDATE notification_delivery SET created_at = now() - ?::interval WHERE notification_id IN "
				+ "(SELECT id FROM notification WHERE appointment_id = ?)", interval, appointmentId);
		jdbc.update("UPDATE notification SET created_at = now() - ?::interval WHERE appointment_id = ?", interval,
				appointmentId);
	}

	private long notificationCount(UUID appointmentId) {
		return jdbc.queryForObject("SELECT count(*) FROM notification WHERE appointment_id = ? AND user_id = ?",
				Long.class, appointmentId, customer.id());
	}

	private long deliveryCount(UUID appointmentId) {
		return jdbc.queryForObject("SELECT count(*) FROM notification_delivery WHERE appointment_id = ? AND user_id = ?",
				Long.class, appointmentId, customer.id());
	}

	private UUID publication(String listener, String age, boolean completed) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO event_publication (id, listener_id, event_type, serialized_event, publication_date,
				    completion_date, status, completion_attempts)
				VALUES (?, ?, 'com.salon.Test', '{}', now() - ?::interval - interval '1 minute',
				    CASE WHEN ? THEN now() - ?::interval END, CASE WHEN ? THEN 'COMPLETED' ELSE 'FAILED' END, 1)
				""", id, listener, age, completed, age, completed);
		return id;
	}

}

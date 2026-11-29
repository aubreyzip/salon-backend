package com.salon.notification;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.RecordingMessagingConfiguration.RecordingPushGateway;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.booking.AppointmentEvent;
import com.salon.messaging.PushMessage;
import com.salon.notification.application.DeliveryWorker;
import com.salon.notification.application.ReminderJobs;
import com.salon.notification.domain.DeliveryChannel;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationDelivery;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.notification.domain.NotificationKind;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.Reminder;
import com.salon.notification.domain.ReminderKind;
import com.salon.notification.domain.ReminderRepository;
import com.salon.notification.domain.ReminderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Customer reminders (ADR-0014 decisions 46, 49, 57, 58, 60): reconciled from the current
 * appointment, checked again and sent through the outbox per the reminder preferences.
 */
@IntegrationTest
@RecordApplicationEvents
class ReminderIntegrationTests {

	private static final Duration DAY_AHEAD = Duration.ofHours(24);

	@Autowired
	TestApi api;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ReminderRepository reminders;

	@Autowired
	ReminderJobs jobs;

	@Autowired
	DeliveryWorker worker;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	NotificationDeliveryRepository deliveries;

	@Autowired
	RecordingPushGateway push;

	@Autowired
	ApplicationEventPublisher publisher;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	ApplicationEvents events;

	private BookableSalon salon;

	private UUID cut;

	private UUID ayse;

	private TestUser customer;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Hatırlatma Salonu");
		salon.bookingPolicy(true, 60, 120, 120);
		cut = salon.service("Cut", 60);
		ayse = salon.staff("Ayşe", "10:00", "14:00", cut);
		customer = api.signUpCustomer("Reminded Customer");
	}

	@Test
	void aConfirmedBookingIsRemindedADayAhead() throws Exception {
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();

		Reminder reminder = reminderOf(id).orElseThrow();
		assertThat(reminder.getStatus()).isEqualTo(ReminderStatus.SCHEDULED);
		assertThat(reminder.getStartAt()).isEqualTo(at(DAY, "10:00"));
		assertThat(reminder.getDueAt()).isEqualTo(at(DAY, "10:00").minus(DAY_AHEAD));
		assertThat(reminder.getUserId()).isEqualTo(customer.id());
	}

	@Test
	void aRequestIsRemindedOnlyOnceTheSalonConfirmsIt() throws Exception {
		salon.bookingPolicy(false, 60, 120, 120);
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();
		assertThat(reminderOf(id)).isEmpty();

		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/confirm", null)
			.andExpect(status().isOk());
		awaitListeners();

		assertThat(reminderOf(id).orElseThrow().getStatus()).isEqualTo(ReminderStatus.SCHEDULED);
	}

	@Test
	void aRescheduleMovesItAndACancellationCancelsIt() throws Exception {
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		api.postWithKey(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/reschedule",
				"{\"start\": \"" + at(DAY, "12:00") + "\"}")
			.andExpect(status().isOk());
		awaitListeners();

		Reminder moved = reminderOf(id).orElseThrow();
		assertThat(moved.getStatus()).isEqualTo(ReminderStatus.SCHEDULED);
		assertThat(moved.getDueAt()).isEqualTo(at(DAY, "12:00").minus(DAY_AHEAD));

		api.post(customer.accessToken(), "/api/v1/me/appointments/" + id + "/cancel", "{}").andExpect(status().isOk());
		awaitListeners();

		Reminder cancelled = reminderOf(id).orElseThrow();
		assertThat(cancelled.getStatus()).isEqualTo(ReminderStatus.CANCELLED);
		assertThat(cancelled.getReason()).isEqualTo("CANCELLED");
		assertThat(cancelled.getDueAt()).isNull();
	}

	@Test
	void aLateEventDoesNotRestoreACancelledReminder() throws Exception {
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		api.post(customer.accessToken(), "/api/v1/me/appointments/" + id + "/cancel", "{}").andExpect(status().isOk());
		awaitListeners();
		AppointmentEvent booked = events.stream(AppointmentEvent.Booked.class)
			.filter(event -> event.appointmentId().equals(id))
			.findFirst()
			.orElseThrow();

		// The booking event handled again, after the cancellation: reconciled from the current state.
		transactions.executeWithoutResult(status -> publisher.publishEvent(booked));
		awaitListeners();

		assertThat(reminderOf(id).orElseThrow().getStatus()).isEqualTo(ReminderStatus.CANCELLED);
	}

	@Test
	void walkInClientsGetNoReminder() throws Exception {
		UUID walkIn = salon.walkIn("Walk-in Client");
		salon.bookAtSalon(salon.owner, walkIn, ayse, at(DAY, "11:00"), cut).andExpect(status().isCreated());
		awaitListeners();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM reminder WHERE salon_id = ?", Long.class,
				salon.salonId)).isZero();
	}

	@Test
	void aDueReminderIsSentInAppAndByPushOnce() throws Exception {
		String token = "tok-rm-" + UUID.randomUUID();
		register(customer, token);
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();
		makeDue(id);

		jobs.sendDue();
		jobs.sendDue();

		Reminder sent = reminderOf(id).orElseThrow();
		assertThat(sent.getStatus()).isEqualTo(ReminderStatus.SENT);
		List<Notification> reminded = remindersFor(customer);
		assertThat(reminded).hasSize(1);
		assertThat(reminded.getFirst().getId()).isEqualTo(sent.getNotificationId());
		assertThat(reminded.getFirst().getStartAt()).isEqualTo(at(DAY, "10:00"));
		assertThat(deliveries.findByNotificationId(sent.getNotificationId()))
			.extracting(NotificationDelivery::getChannel)
			.containsExactly(DeliveryChannel.PUSH);

		// Deliveries wait for 09:00 if the job ran during quiet hours (decision 50).
		jdbc.update("UPDATE notification_delivery SET due_at = now() - interval '1 second' WHERE notification_id = ?",
				sent.getNotificationId());
		worker.deliverDue();
		PushMessage message = push.sentTo(token)
			.stream()
			.filter(m -> m.data().get("kind").equals("APPOINTMENT_REMINDER"))
			.findFirst()
			.orElseThrow();
		assertThat(message.title()).isEqualTo("Randevu hatırlatması");
		assertThat(message.body()).contains("Hatırlatma Salonu", "10:00");
	}

	@Test
	void preferencesChooseTheReminderChannels() throws Exception {
		// Defaults, no push device: SMS (decisions 57, 58).
		UUID bySms = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		// Push off, but a device: no SMS either, since SMS reminders are only a fallback.
		TestUser pushOff = api.signUpCustomer("Push-off Customer");
		register(pushOff, "tok-po-" + UUID.randomUUID());
		preferences(pushOff, false, true);
		UUID silent = salon.booked(pushOff, ayse, at(DAY, "11:00"), cut);
		// Both off, no device: in-app only.
		TestUser allOff = api.signUpCustomer("All-off Customer");
		preferences(allOff, false, false);
		UUID inAppOnly = salon.booked(allOff, ayse, at(DAY, "12:00"), cut);
		awaitListeners();
		makeDue(bySms);
		makeDue(silent);
		makeDue(inAppOnly);

		jobs.sendDue();

		assertThat(channelsOf(bySms)).containsExactly(DeliveryChannel.SMS);
		assertThat(channelsOf(silent)).isEmpty();
		assertThat(channelsOf(inAppOnly)).isEmpty();
		assertThat(remindersFor(allOff)).hasSize(1);
	}

	@Test
	void aReminderThatNoLongerAppliesIsSkippedAtSendTime() throws Exception {
		UUID moved = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		TestUser disabled = api.signUpCustomer("Disabled Reminder Customer");
		UUID inactive = salon.booked(disabled, ayse, at(DAY, "12:00"), cut);
		awaitListeners();
		makeDue(moved);
		makeDue(inactive);
		// Computed for another start (its reschedule not reconciled yet), and an account disabled since.
		jdbc.update("UPDATE reminder SET start_at = start_at + interval '1 hour' WHERE appointment_id = ?", moved);
		jdbc.update("UPDATE user_account SET status = 'DISABLED' WHERE id = ?", disabled.id());

		jobs.sendDue();

		assertThat(reminderOf(moved).orElseThrow().getStatus()).isEqualTo(ReminderStatus.SKIPPED);
		assertThat(reminderOf(moved).orElseThrow().getReason()).isEqualTo("START_CHANGED");
		assertThat(reminderOf(inactive).orElseThrow().getReason()).isEqualTo("ACCOUNT_INACTIVE");
		assertThat(remindersFor(customer)).isEmpty();
	}

	private Optional<Reminder> reminderOf(UUID appointmentId) {
		return reminders.findByAppointmentIdAndKind(appointmentId, ReminderKind.CUSTOMER_24H);
	}

	private List<Notification> remindersFor(TestUser user) {
		return notifications.findByUserIdOrderByCreatedAtDesc(user.id())
			.stream()
			.filter(notification -> notification.getKind() == NotificationKind.APPOINTMENT_REMINDER)
			.toList();
	}

	private List<DeliveryChannel> channelsOf(UUID appointmentId) {
		UUID notification = reminderOf(appointmentId).orElseThrow().getNotificationId();
		return deliveries.findByNotificationId(notification).stream().map(NotificationDelivery::getChannel).toList();
	}

	private void makeDue(UUID appointmentId) {
		jdbc.update("UPDATE reminder SET due_at = now() - interval '1 second' WHERE appointment_id = ?", appointmentId);
	}

	private void register(TestUser user, String token) throws Exception {
		api.put(user.accessToken(), "/api/v1/me/devices", """
				{"applicationId": "com.salon.test", "platform": "ANDROID", "token": "%s"}
				""".formatted(token)).andExpect(status().isOk());
	}

	private void preferences(TestUser user, boolean push, boolean sms) throws Exception {
		api.put(user.accessToken(), "/api/v1/me/notification-preferences",
				"{\"reminders\": {\"push\": %s, \"sms\": %s}}".formatted(push, sms))
			.andExpect(status().isOk());
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
					Long.class) == 0);
	}

}

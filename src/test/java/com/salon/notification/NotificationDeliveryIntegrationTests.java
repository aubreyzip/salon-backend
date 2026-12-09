package com.salon.notification;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import com.salon.BookableSalon;
import com.salon.Concurrently;
import com.salon.IntegrationTest;
import com.salon.RecordingMessagingConfiguration.RecordingPushGateway;
import com.salon.RecordingMessagingConfiguration.RecordingSmsGateway;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.booking.AppointmentEvent;
import com.salon.identity.UserDirectory;
import com.salon.messaging.PushMessage;
import com.salon.messaging.SmsMessage;
import com.salon.notification.application.DeliveryWorker;
import com.salon.notification.domain.DeliveryChannel;
import com.salon.notification.domain.DeliveryStatus;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationDelivery;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.notification.domain.NotificationKind;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.PushDeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.ZONE;
import static com.salon.BookableSalon.at;
import static com.salon.TestApi.read;
import static com.salon.notification.domain.NotificationKind.BOOKING_CONFIRMED;
import static com.salon.notification.domain.NotificationKind.BOOKING_REQUESTED;
import static com.salon.notification.domain.NotificationKind.CANCELLED_BY_SALON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * External delivery (ADR-0014 decisions 45, 57, 59; outbox stage 2): which deliveries the listener
 * creates, and how the worker sends, retries, takes over leases, orders and skips them.
 */
@IntegrationTest
@RecordApplicationEvents
class NotificationDeliveryIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	DeliveryWorker worker;

	@Autowired
	NotificationDeliveryRepository deliveries;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	PushDeviceRepository devices;

	@Autowired
	UserDirectory users;

	@Autowired
	RecordingPushGateway push;

	@Autowired
	RecordingSmsGateway sms;

	@Autowired
	ApplicationEventPublisher publisher;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	ApplicationEvents events;

	private BookableSalon salon;

	private UUID cut;

	private UUID ayse;

	private TestUser ayseUser;

	private TestUser customer;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Teslimat Salonu");
		salon.bookingPolicy(false, 60, 120, 120);
		cut = salon.service("Cut", 60);
		ayseUser = api.signUp("Ayşe");
		ayse = salon.member("STAFF", ayseUser, salon.branchId);
		salon.skills(ayse, cut);
		salon.workingHours(ayse, salon.branchId, "10:00", "14:00");
		customer = api.signUpCustomer("Delivered Customer");
	}

	@Test
	void everyNotificationIsPushedToEachActiveDeviceAndRecordedAsSubmittedOnly() throws Exception {
		String phone = token("phone");
		String tablet = token("tablet");
		String stylist = token("stylist");
		register(customer, "ANDROID", phone);
		register(customer, "IOS", tablet);
		register(ayseUser, "ANDROID", stylist);

		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		confirm(id);
		awaitListeners();

		assertThat(deliveriesOf(customer)).hasSize(4).allMatch(d -> d.getChannel() == DeliveryChannel.PUSH);
		assertThat(deliveriesOf(ayseUser)).hasSize(1);
		// The owner, the desk here, has no device: in-app only.
		assertThat(deliveriesOf(salon.owner)).isEmpty();

		worker.deliverDue();

		assertThat(deliveriesOf(customer)).allSatisfy(delivery -> {
			assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.SUBMITTED);
			assertThat(delivery.getProviderMessageId()).isEqualTo("test-" + delivery.getId());
			assertThat(delivery.getAttempts()).isEqualTo(1);
			assertThat(delivery.getFinishedAt()).isNotNull();
			assertThat(delivery.getDestinationMasked()).matches("(ANDROID|IOS) tok-[a-z]{2}\\*\\*\\*");
		});
		PushMessage confirmed = push.sentTo(phone)
			.stream()
			.filter(message -> message.data().get("kind").equals("BOOKING_CONFIRMED"))
			.findFirst()
			.orElseThrow();
		assertThat(confirmed.title()).isEqualTo("Randevunuz onaylandı");
		assertThat(confirmed.body()).contains("Teslimat Salonu", "10:00");
		assertThat(confirmed.data()).containsEntry("appointmentId", id.toString()).containsKey("notificationId");
		assertThat(confirmed.applicationId()).isEqualTo("com.salon.test");
		assertThat(push.sentTo(tablet)).hasSize(2);
		assertThat(push.sentTo(stylist)).extracting(message -> message.data().get("kind"))
			.containsExactly("STAFF_NEW_APPOINTMENT");
		// The customer has a push device, so the confirmation needs no SMS fallback (decision 57).
		// (The only SMS is the phone verification code from signing up.)
		assertThat(sms.sentTo(phoneOf(customer))).extracting(SmsMessage::text)
			.noneMatch(text -> text.contains("Teslimat Salonu"));
	}

	@Test
	void smsGoesOutForSalonChangesAndAsFallbackWithoutAPushDevice() throws Exception {
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		confirm(id);
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/cancel",
				"{\"reason\": \"Salon kapalı\"}")
			.andExpect(status().isOk());
		UUID own = salon.booked(customer, ayse, at(DAY, "12:00"), cut);
		api.post(customer.accessToken(), "/api/v1/me/appointments/" + own + "/cancel", "{}")
			.andExpect(status().isOk());
		awaitListeners();

		// Request received and the own cancellation: confirmations of the customer's own actions.
		List<NotificationDelivery> smsDeliveries = deliveriesOf(customer);
		assertThat(smsDeliveries).allMatch(d -> d.getChannel() == DeliveryChannel.SMS);
		assertThat(smsDeliveries).extracting(this::kindOf)
			.containsExactlyInAnyOrder(BOOKING_CONFIRMED, CANCELLED_BY_SALON);
		// The appointment is days ahead: during quiet hours the SMS waits until 09:00 (decision 59).
		assertThat(smsDeliveries).allSatisfy(d -> assertThat(d.getDueAt()).isEqualTo(expectedSmsDue(d.getCreatedAt())));
		assertThat(deliveriesOf(ayseUser)).isEmpty();

		makeDue(smsDeliveries);
		worker.deliverDue();

		assertThat(deliveriesOf(customer)).allMatch(d -> d.getStatus() == DeliveryStatus.SUBMITTED)
			.allMatch(d -> d.getDestinationMasked().equals(phoneOf(customer).substring(0, 6) + "*****"
					+ phoneOf(customer).substring(11)));
		assertThat(sms.sentTo(phoneOf(customer))).extracting(SmsMessage::text)
			.anySatisfy(text -> assertThat(text).contains("Teslimat Salonu", "onaylandı"))
			.anySatisfy(text -> assertThat(text).contains("iptal etti", "Gerekçe: Salon kapalı"));
	}

	@Test
	void salonChangesAlsoGoBySmsWhenTheCustomerHasAPushDevice() throws Exception {
		register(customer, "ANDROID", token("phone"));
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/reject", "{\"reason\": \"Dolu\"}")
			.andExpect(status().isOk());
		UUID other = salon.booked(customer, ayse, at(DAY, "12:00"), cut);
		confirm(other);
		api.postWithKey(salon.owner.accessToken(), salon.path + "/appointments/" + other + "/reschedule",
				"{\"start\": \"" + at(DAY, "13:00") + "\"}")
			.andExpect(status().isOk());
		awaitListeners();

		assertThat(deliveriesOf(customer)).filteredOn(d -> d.getChannel() == DeliveryChannel.SMS)
			.extracting(this::kindOf)
			.containsExactly(NotificationKind.RESCHEDULED_BY_SALON);
		assertThat(deliveriesOf(customer)).filteredOn(d -> d.getChannel() == DeliveryChannel.PUSH).hasSize(5);
	}

	@Test
	void aRedeliveredEventCreatesNoDeliveriesTwice() throws Exception {
		register(customer, "ANDROID", token("again"));
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/reject", "{\"reason\": \"Dolu\"}")
			.andExpect(status().isOk());
		awaitListeners();
		List<UUID> before = deliveriesOf(customer).stream().map(NotificationDelivery::getId).toList();

		for (AppointmentEvent event : events.stream(AppointmentEvent.class)
			.filter(event -> event.appointmentId().equals(id))
			.toList()) {
			transactions.executeWithoutResult(status -> publisher.publishEvent(event));
		}
		awaitListeners();

		assertThat(before).hasSize(2);
		assertThat(deliveriesOf(customer)).extracting(NotificationDelivery::getId)
			.containsExactlyInAnyOrderElementsOf(before);
	}

	@Test
	void aSalonBookingFallsBackToSmsWithoutAPushDevice() throws Exception {
		// Decision 68: the customer may not know about a booking the salon made for them.
		salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		UUID client = jdbc.queryForObject("SELECT id FROM salon_client WHERE salon_id = ? AND user_id = ?", UUID.class,
				salon.salonId, customer.id());
		salon.bookAtSalon(salon.owner, client, ayse, at(DAY, "12:00"), cut).andExpect(status().isCreated());
		awaitListeners();

		assertThat(deliveriesOf(customer)).extracting(this::kindOf).containsExactly(NotificationKind.BOOKED_BY_SALON);
		assertThat(onlyDelivery(customer).getChannel()).isEqualTo(DeliveryChannel.SMS);
	}

	@Test
	void aDeliveryForAnAppointmentThatHasStartedLapses() throws Exception {
		String token = token("lapsed");
		register(customer, "ANDROID", token);
		salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();
		NotificationDelivery delivery = onlyDelivery(customer);
		// As if its retries had run past the start (decision 69).
		jdbc.update("UPDATE notification SET start_at = now() - interval '1 minute' WHERE id = ?",
				delivery.getNotificationId());

		worker.deliverDue();

		NotificationDelivery lapsed = deliveries.findById(delivery.getId()).orElseThrow();
		assertThat(lapsed.getStatus()).isEqualTo(DeliveryStatus.SKIPPED);
		assertThat(lapsed.getLastError()).isEqualTo("LAPSED");
		assertThat(push.sentTo(token)).isEmpty();
	}

	@Test
	void failedAttemptsAreRetriedWithBackoffUntilTheyFail() throws Exception {
		String token = token("failing");
		register(customer, "ANDROID", token);
		push.failDeliveryTo(token);
		try {
			salon.booked(customer, ayse, at(DAY, "10:00"), cut);
			awaitListeners();
			UUID id = onlyDelivery(customer).getId();

			for (Duration backoff : NotificationDelivery.BACKOFF) {
				Instant before = Instant.now();
				worker.deliverDue();
				Instant after = Instant.now();
				NotificationDelivery retried = deliveries.findById(id).orElseThrow();
				assertThat(retried.getStatus()).isEqualTo(DeliveryStatus.PENDING);
				assertThat(retried.getLastError()).isEqualTo("PROVIDER_ERROR");
				assertThat(retried.getDueAt()).isBetween(before.plus(backoff).minusMillis(1), after.plus(backoff));
				// Not due yet: another run leaves it alone.
				worker.deliverDue();
				assertThat(deliveries.findById(id).orElseThrow().getAttempts()).isEqualTo(retried.getAttempts());
				makeDue(List.of(retried));
			}
			worker.deliverDue();

			NotificationDelivery failed = deliveries.findById(id).orElseThrow();
			assertThat(failed.getStatus()).isEqualTo(DeliveryStatus.FAILED);
			assertThat(failed.getAttempts()).isEqualTo(NotificationDelivery.MAX_ATTEMPTS);
			assertThat(failed.getFinishedAt()).isNotNull();
			assertThat(push.sentTo(token)).isEmpty();
		}
		finally {
			push.restoreDeliveryTo(token);
		}
	}

	@Test
	void anExpiredLeaseIsTakenOverAndTheLateResultIsDiscarded() throws Exception {
		String token = token("lease");
		register(customer, "ANDROID", token);
		salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();
		UUID id = onlyDelivery(customer).getId();

		// A worker that crashed after claiming: SENDING with an expired lease.
		jdbc.update("""
				UPDATE notification_delivery SET status = 'SENDING', attempts = 1, claim_id = ?,
				    lease_until = now() - interval '1 second' WHERE id = ?
				""", UUID.randomUUID(), id);
		worker.deliverDue();

		NotificationDelivery takenOver = deliveries.findById(id).orElseThrow();
		assertThat(takenOver.getStatus()).isEqualTo(DeliveryStatus.SUBMITTED);
		assertThat(takenOver.getAttempts()).isEqualTo(2);
		assertThat(push.sentTo(token)).hasSize(1);

		// A slow send: its lease expires meanwhile and a second worker sends it again.
		salon.booked(customer, ayse, at(DAY, "12:00"), cut);
		awaitListeners();
		UUID slow = deliveriesOf(customer).stream()
			.filter(d -> d.getStatus() == DeliveryStatus.PENDING)
			.findFirst()
			.orElseThrow()
			.getId();
		push.duringNextSendTo(token, () -> {
			jdbc.update("UPDATE notification_delivery SET lease_until = now() - interval '1 second' WHERE id = ?",
					slow);
			worker.deliverDue();
		});
		worker.deliverDue();

		// At-least-once: sent twice with the same idempotency key; the late result does not overwrite.
		assertThat(push.sentTo(token)).filteredOn(message -> message.idempotencyKey().equals(slow.toString()))
			.hasSize(2);
		NotificationDelivery resent = deliveries.findById(slow).orElseThrow();
		assertThat(resent.getStatus()).isEqualTo(DeliveryStatus.SUBMITTED);
		assertThat(resent.getAttempts()).isEqualTo(2);
	}

	@Test
	void twoWorkersInParallelSendEachDeliveryOnceAndInHistoryOrder() throws Exception {
		List<String> tokens = List.of(token("one"), token("two"), token("three"));
		for (String token : tokens) {
			register(customer, "ANDROID", token);
		}
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		confirm(id);
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + id + "/cancel",
				"{\"reason\": \"Arıza\"}")
			.andExpect(status().isOk());
		awaitListeners();

		List<Callable<Integer>> workers = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			workers.add(worker::deliverDue);
		}
		Concurrently.run(workers);
		worker.deliverDue();

		assertThat(deliveriesOf(customer)).filteredOn(d -> d.getChannel() == DeliveryChannel.PUSH)
			.hasSize(9)
			.allMatch(d -> d.getStatus() == DeliveryStatus.SUBMITTED && d.getAttempts() == 1);
		for (String token : tokens) {
			List<PushMessage> sent = push.sentTo(token);
			assertThat(sent).extracting(PushMessage::idempotencyKey).doesNotHaveDuplicates();
			assertThat(sent).extracting(message -> message.data().get("kind"))
				.containsExactly("BOOKING_REQUESTED", "BOOKING_CONFIRMED", "CANCELLED_BY_SALON");
		}
	}

	@Test
	void aLaterDeliveryWaitsWhileAnEarlierOneIsUnfinished() throws Exception {
		String token = token("ordered");
		register(customer, "ANDROID", token);
		push.failDeliveryTo(token);
		UUID id;
		try {
			id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
			awaitListeners();
			worker.deliverDue();
		}
		finally {
			push.restoreDeliveryTo(token);
		}
		NotificationDelivery requested = onlyDelivery(customer);
		assertThat(requested.getStatus()).isEqualTo(DeliveryStatus.PENDING);

		confirm(id);
		awaitListeners();
		worker.deliverDue();
		// The confirmation is due, but the request (retrying in a minute) must go first.
		assertThat(push.sentTo(token)).isEmpty();

		makeDue(List.of(requested));
		worker.deliverDue();

		assertThat(push.sentTo(token)).extracting(message -> message.data().get("kind"))
			.containsExactly("BOOKING_REQUESTED", "BOOKING_CONFIRMED");
	}

	@Test
	void anInvalidTokenFailsAndTheDeviceIsNotUsedAgain() throws Exception {
		String token = token("invalid");
		UUID device = register(customer, "IOS", token);
		push.reportInvalid(token);
		UUID id = salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();
		worker.deliverDue();

		NotificationDelivery failed = onlyDelivery(customer);
		assertThat(failed.getStatus()).isEqualTo(DeliveryStatus.FAILED);
		assertThat(failed.getLastError()).isEqualTo("INVALID_TOKEN");
		assertThat(failed.getAttempts()).isEqualTo(1);
		assertThat(devices.findById(device).orElseThrow().isActive()).isFalse();

		confirm(id);
		awaitListeners();

		// No active device left: no push, and the confirmation falls back to SMS.
		Notification confirmed = notifications.findByUserIdOrderByCreatedAtDesc(customer.id())
			.stream()
			.filter(notification -> notification.getKind() == BOOKING_CONFIRMED)
			.findFirst()
			.orElseThrow();
		assertThat(deliveries.findByNotificationId(confirmed.getId())).extracting(NotificationDelivery::getChannel)
			.containsExactly(DeliveryChannel.SMS);
	}

	@Test
	void deliveriesThatNoLongerApplyAreSkipped() throws Exception {
		String shared = token("shared");
		String removed = token("removed");
		register(customer, "ANDROID", shared);
		UUID removedDevice = register(customer, "IOS", removed);
		// Signed up first: signing up delivers what is due (its code goes through the outbox).
		TestUser other = api.signUp("Other");
		salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		awaitListeners();

		// Another user signs in on the shared device; the other device is removed (sign-out).
		register(other, "ANDROID", shared);
		api.delete(customer.accessToken(), "/api/v1/me/devices/" + removedDevice).andExpect(status().isNoContent());
		worker.deliverDue();

		assertThat(deliveriesOf(customer)).hasSize(2).allSatisfy(delivery -> {
			assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.SKIPPED);
			assertThat(delivery.getLastError()).isEqualTo("DEVICE_UNAVAILABLE");
		});
		assertThat(push.sentTo(shared)).isEmpty();
		assertThat(push.sentTo(removed)).isEmpty();

		// A disabled account gets nothing sent.
		TestUser disabled = api.signUpCustomer("Disabled Customer");
		register(disabled, "ANDROID", token("disabled"));
		salon.booked(disabled, ayse, at(DAY, "12:00"), cut);
		awaitListeners();
		jdbc.update("UPDATE user_account SET status = 'DISABLED' WHERE id = ?", disabled.id());
		worker.deliverDue();

		assertThat(onlyDelivery(disabled).getStatus()).isEqualTo(DeliveryStatus.SKIPPED);
		assertThat(onlyDelivery(disabled).getLastError()).isEqualTo("ACCOUNT_INACTIVE");
	}

	private UUID register(TestUser user, String platform, String token) throws Exception {
		return UUID.fromString(read(api.put(user.accessToken(), "/api/v1/me/devices", """
				{"applicationId": "com.salon.test", "platform": "%s", "token": "%s"}
				""".formatted(platform, token)).andExpect(status().isOk()), "$.id"));
	}

	/** Unique per test run (the database is shared); the first six characters show in the masked form. */
	private static String token(String name) {
		return "tok-" + name.substring(0, 2) + "-" + UUID.randomUUID();
	}

	private void confirm(UUID appointmentId) throws Exception {
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + appointmentId + "/confirm", null)
			.andExpect(status().isOk());
	}

	/** The user's notification deliveries (not account messages such as verification codes). */
	private List<NotificationDelivery> deliveriesOf(TestUser user) {
		return deliveries.findByUserId(user.id()).stream().filter(d -> d.getNotificationId() != null).toList();
	}

	private NotificationDelivery onlyDelivery(TestUser user) {
		List<NotificationDelivery> found = deliveriesOf(user);
		assertThat(found).hasSize(1);
		return found.getFirst();
	}

	private NotificationKind kindOf(NotificationDelivery delivery) {
		return notifications.findById(delivery.getNotificationId()).orElseThrow().getKind();
	}

	private String phoneOf(TestUser user) {
		return users.find(user.id()).orElseThrow().phoneE164();
	}

	private void makeDue(List<NotificationDelivery> due) {
		for (NotificationDelivery delivery : due) {
			jdbc.update("UPDATE notification_delivery SET due_at = now() - interval '1 second' WHERE id = ?",
					delivery.getId());
		}
	}

	/** Decision 59 for an appointment days ahead: now during the day, otherwise the next 09:00. */
	private static Instant expectedSmsDue(Instant createdAt) {
		ZonedDateTime local = createdAt.atZone(ZONE);
		LocalTime time = local.toLocalTime();
		if (!time.isBefore(LocalTime.of(9, 0)) && time.isBefore(LocalTime.of(21, 0))) {
			return createdAt;
		}
		ZonedDateTime morning = time.isBefore(LocalTime.of(9, 0)) ? local : local.plusDays(1);
		return morning.toLocalDate().atTime(9, 0).atZone(ZONE).toInstant();
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
					Long.class) == 0);
	}

}

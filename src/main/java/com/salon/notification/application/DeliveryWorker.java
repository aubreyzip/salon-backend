package com.salon.notification.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import com.salon.identity.AccountMessageRequested;
import com.salon.identity.AccountMessages;
import com.salon.identity.UserDirectory;
import com.salon.identity.UserSummary;
import com.salon.messaging.EmailGateway;
import com.salon.messaging.EmailMessage;
import com.salon.messaging.OutgoingMessage;
import com.salon.messaging.PushGateway;
import com.salon.messaging.PushMessage;
import com.salon.messaging.PushResult;
import com.salon.messaging.SmsGateway;
import com.salon.messaging.SmsMessage;
import com.salon.notification.domain.DeliveryChannel;
import com.salon.notification.domain.DeliveryStatus;
import com.salon.notification.domain.MessageKind;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationDelivery;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.PushDevice;
import com.salon.notification.domain.PushDeviceRepository;
import com.salon.salons.InvitationMessages;
import com.salon.shared.EmailAddresses;
import com.salon.shared.PhoneNumbers;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stage 2 of the outbox (ADR-0014): sends due deliveries, with provider calls outside any
 * transaction. Each batch runs three steps:
 * <ol>
 * <li>A short transaction claims due deliveries ({@code FOR UPDATE SKIP LOCKED}, so several
 * instances never claim the same row), resolves the token or phone number and the text, and marks
 * them {@code SENDING} under a lease. Deliveries that no longer apply are {@code SKIPPED}, also
 * when the appointment they are about has started (decision 69).</li>
 * <li>The provider is called, without a transaction.</li>
 * <li>A new short transaction records the result, if the claim is still current: {@code SUBMITTED},
 * or a retry with backoff ({@link NotificationDelivery#BACKOFF}), or {@code FAILED}.</li>
 * </ol>
 * A crash between steps 1 and 3 leaves the delivery {@code SENDING}; once the lease expires it is
 * claimed again (at-least-once; the delivery id is the provider's idempotency key). An
 * appointment's deliveries to one destination are sent in history order: a later one waits while an
 * earlier one is unfinished. Scheduling is in {@code NotificationScheduler}; tests call
 * {@link #deliverDue()} directly.
 * <p>
 * Account messages (ADR-0011) are built in step 1 by the module that owns them
 * ({@link AccountMessages}, {@link InvitationMessages}), which mints a new code or token and stores
 * its hash in the claiming transaction. The secret exists only in memory until it is sent, and a
 * retry mints a new one, so the secret of a failed send never works. Messages that no longer apply
 * (a code replaced or used, an invitation cancelled) are skipped.
 */
@Service
public class DeliveryWorker {

	private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

	static final int BATCH_SIZE = 50;

	/** Longer than any provider call may take (they must time out well before). */
	static final Duration LEASE = Duration.ofMinutes(5);

	/** Bounds one run; the next run continues. */
	private static final int MAX_BATCHES = 100;

	private final NotificationDeliveryRepository deliveries;

	private final NotificationRepository notifications;

	private final PushDeviceRepository devices;

	private final UserDirectory users;

	private final NotificationTexts texts;

	private final PushGateway push;

	private final SmsGateway sms;

	private final EmailGateway emails;

	private final AccountMessages accountMessages;

	private final InvitationMessages invitationMessages;

	private final JdbcClient jdbc;

	private final TransactionTemplate transactions;

	private final MeterRegistry meters;

	private final Clock clock;

	DeliveryWorker(NotificationDeliveryRepository deliveries, NotificationRepository notifications,
			PushDeviceRepository devices, UserDirectory users, NotificationTexts texts, PushGateway push, SmsGateway sms,
			EmailGateway emails, AccountMessages accountMessages, InvitationMessages invitationMessages,
			JdbcClient jdbc, PlatformTransactionManager transactionManager, MeterRegistry meters, Clock clock) {
		this.deliveries = deliveries;
		this.notifications = notifications;
		this.devices = devices;
		this.users = users;
		this.texts = texts;
		this.push = push;
		this.sms = sms;
		this.emails = emails;
		this.accountMessages = accountMessages;
		this.invitationMessages = invitationMessages;
		this.jdbc = jdbc;
		this.transactions = new TransactionTemplate(transactionManager);
		this.meters = meters;
		this.clock = clock;
	}

	/**
	 * Sends what is due now, batch by batch, until nothing due is left.
	 * @return how many deliveries were handled (sent, retried, failed or skipped)
	 */
	public int deliverDue() {
		int total = 0;
		for (int batch = 0; batch < MAX_BATCHES; batch++) {
			Claimed claimed = transactions.execute(status -> claimBatch());
			if (claimed == null || claimed.handled() == 0) {
				break;
			}
			for (Send send : claimed.sends()) {
				Outcome outcome = send(send);
				transactions.executeWithoutResult(status -> record(send, outcome));
			}
			total += claimed.handled();
		}
		return total;
	}

	private Claimed claimBatch() {
		Instant now = clock.instant();
		List<UUID> due = jdbc.sql("""
				SELECT d.id FROM notification_delivery d
				WHERE ((d.status = 'PENDING' AND d.due_at <= :now) OR (d.status = 'SENDING' AND d.lease_until <= :now))
				  AND NOT EXISTS (
				    SELECT 1 FROM notification_delivery e
				    WHERE e.appointment_id = d.appointment_id AND e.user_id = d.user_id AND e.channel = d.channel
				      AND e.device_id IS NOT DISTINCT FROM d.device_id
				      AND e.status IN ('PENDING', 'SENDING')
				      AND (e.ordered_at, e.notification_id) < (d.ordered_at, d.notification_id))
				ORDER BY d.due_at
				LIMIT :limit
				FOR UPDATE OF d SKIP LOCKED
				""").param("now", Timestamp.from(now)).param("limit", BATCH_SIZE).query(UUID.class).list();
		List<Send> sends = new ArrayList<>();
		for (NotificationDelivery delivery : deliveries.findAllById(due)) {
			prepare(delivery, now).ifPresent(sends::add);
		}
		return new Claimed(sends, due.size());
	}

	/** Claims the delivery for sending, or finishes it here when it must not be sent. */
	private Optional<Send> prepare(NotificationDelivery delivery, Instant now) {
		if (delivery.attemptsExhausted()) {
			// The last attempt's lease expired without a result.
			finish(delivery, d -> d.attemptFailed("LEASE_EXPIRED", now));
			return Optional.empty();
		}
		if (delivery.getMessageKind() != null) {
			return prepareAccountMessage(delivery, now);
		}
		Optional<UserSummary> user = users.find(delivery.getUserId()).filter(UserSummary::active);
		if (user.isEmpty()) {
			finish(delivery, d -> d.skip("ACCOUNT_INACTIVE", now));
			return Optional.empty();
		}
		Notification notification = notifications.findById(delivery.getNotificationId()).orElseThrow();
		if (notification.getKind().lapsesAtStart() && notification.getStartAt() != null
				&& !notification.getStartAt().isAfter(now)) {
			// The appointment has started: the message no longer helps (decision 69).
			finish(delivery, d -> d.skip("LAPSED", now));
			return Optional.empty();
		}
		NotificationTexts.Text text = texts.render(notification, NotificationTexts.TURKISH);
		if (delivery.getChannel() == DeliveryChannel.PUSH) {
			// The device may have been removed, deactivated or registered by another user since.
			Optional<PushDevice> device = Optional.ofNullable(delivery.getDeviceId())
				.flatMap(devices::findById)
				.filter(PushDevice::isActive)
				.filter(d -> d.getUserId().equals(delivery.getUserId()));
			if (device.isEmpty()) {
				finish(delivery, d -> d.skip("DEVICE_UNAVAILABLE", now));
				return Optional.empty();
			}
			PushDevice target = device.get();
			UUID claim = delivery.claim(target.getPlatform() + " " + maskToken(target.getToken()), now, LEASE);
			PushMessage message = new PushMessage(delivery.getId().toString(), target.getApplicationId(),
					target.getPlatform().name(), target.getToken(), text.title(), text.body(), data(notification));
			return Optional.of(new Send(delivery.getId(), claim, message, null, target.getId()));
		}
		String phone = user.get().phoneVerified() ? user.get().phoneE164() : null;
		if (phone == null) {
			finish(delivery, d -> d.skip("NO_VERIFIED_PHONE", now));
			return Optional.empty();
		}
		UUID claim = delivery.claim(PhoneNumbers.mask(phone), now, LEASE);
		return Optional.of(new Send(delivery.getId(), claim, null, new SmsMessage(phone, text.body()), null));
	}

	/** Builds the message now, minting its code or token, or skips it when it no longer applies. */
	private Optional<Send> prepareAccountMessage(NotificationDelivery delivery, Instant now) {
		MessageKind kind = delivery.getMessageKind();
		Optional<OutgoingMessage> message = kind == MessageKind.STAFF_INVITATION
				? invitationMessages.prepare(delivery.getSourceId()).map(OutgoingMessage.class::cast)
				: accountMessages.prepare(AccountMessageRequested.Kind.valueOf(kind.name()), delivery.getSourceId());
		if (message.isEmpty()) {
			finish(delivery, d -> d.skip("NO_LONGER_VALID", now));
			return Optional.empty();
		}
		String masked = switch (message.get()) {
			case EmailMessage email -> EmailAddresses.mask(email.to());
			case SmsMessage text -> PhoneNumbers.mask(text.to());
		};
		UUID claim = delivery.claim(masked, now, LEASE);
		return Optional.of(new Send(delivery.getId(), claim, null, message.get(), null));
	}

	/** Outside any transaction. Provider errors are logged by type only: their text may hold personal data. */
	private Outcome send(Send send) {
		try {
			if (send.push() != null) {
				return switch (push.send(send.push())) {
					case PushResult.Submitted submitted -> new Outcome.Submitted(submitted.providerMessageId());
					case PushResult.InvalidToken invalid -> new Outcome.InvalidToken();
				};
			}
			switch (send.message()) {
				case EmailMessage email -> emails.send(email);
				case SmsMessage text -> sms.send(text);
			}
			return new Outcome.Submitted(null);
		}
		catch (RuntimeException ex) {
			log.warn("Delivery {} failed: {}", send.deliveryId(), ex.getClass().getSimpleName());
			return new Outcome.Failed("PROVIDER_ERROR");
		}
	}

	private void record(Send send, Outcome outcome) {
		Instant now = clock.instant();
		NotificationDelivery delivery = deliveries.findByIdForUpdate(send.deliveryId()).orElseThrow();
		if (!delivery.isClaimedBy(send.claimId())) {
			// The lease expired and another worker took the delivery over; its result counts.
			log.info("Delivery {}: result discarded, the claim was taken over", send.deliveryId());
			return;
		}
		finish(delivery, d -> {
			switch (outcome) {
				case Outcome.Submitted submitted -> d.submitted(submitted.providerMessageId(), now);
				case Outcome.InvalidToken invalid -> {
					d.failPermanently("INVALID_TOKEN", now);
					devices.findById(send.deviceId()).ifPresent(device -> device.deactivate(now));
				}
				case Outcome.Failed failed -> d.attemptFailed(failed.error(), now);
			}
		});
	}

	private void finish(NotificationDelivery delivery, Consumer<NotificationDelivery> change) {
		change.accept(delivery);
		DeliveryStatus status = delivery.getStatus();
		if (status == DeliveryStatus.FAILED) {
			log.warn("Delivery {} ({}) failed after {} attempt(s): {}", delivery.getId(), delivery.getChannel(),
					delivery.getAttempts(), delivery.getLastError());
		}
		meters.counter("salon.notification.deliveries", "channel", delivery.getChannel().name(), "status",
				status.name())
			.increment();
	}

	private static Map<String, String> data(Notification notification) {
		return notification.getAppointmentId() == null
				? Map.of("notificationId", notification.getId().toString(), "kind", notification.getKind().name())
				: Map.of("notificationId", notification.getId().toString(), "kind", notification.getKind().name(),
						"appointmentId", notification.getAppointmentId().toString());
	}

	private static String maskToken(String token) {
		return token.length() <= 6 ? "***" : token.substring(0, 6) + "***";
	}

	private record Claimed(List<Send> sends, int handled) {
	}

	/**
	 * One provider call: a push, or an email or SMS. Holds the token, phone number, email address and
	 * any code in memory only.
	 */
	private record Send(UUID deliveryId, UUID claimId, PushMessage push, OutgoingMessage message, UUID deviceId) {

		@Override
		public String toString() {
			return "Send[deliveryId=" + deliveryId + "]";
		}

	}

	private sealed interface Outcome {

		record Submitted(String providerMessageId) implements Outcome {
		}

		record InvalidToken() implements Outcome {
		}

		record Failed(String error) implements Outcome {
		}

	}

}

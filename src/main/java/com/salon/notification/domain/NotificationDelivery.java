package com.salon.notification.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.salon.shared.BaseEntity;
import com.salon.shared.Ids;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * One external send of a {@link Notification} (ADR-0014, stage 2 of the outbox): a push to one
 * device, or an SMS. Holds the user and a masked destination only; the token or phone number is
 * resolved when it is sent.
 * <p>
 * Or an account message ({@link MessageKind}, ADR-0011): a code or an invitation, by email or SMS,
 * without a notification. It names its source (the verification challenge, the user, or the
 * invitation); the message, its destination and its code or token are produced when it is sent. An
 * invitation may go to an address without an account, so it has no user.
 * <p>
 * Lifecycle: {@code PENDING} → {@code SENDING} (claimed under a lease) → {@code SUBMITTED}, or back
 * to {@code PENDING} with backoff after a failure, {@code FAILED} after the last attempt or a
 * rejected destination, {@code SKIPPED} when it no longer applies. Times are kept at the database's
 * precision (microseconds).
 */
@Entity
@Table(name = "notification_delivery")
public class NotificationDelivery extends BaseEntity {

	/** Waits after the first, second, ... failed attempt; after the last one the delivery fails. */
	public static final List<Duration> BACKOFF = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5),
			Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(6));

	public static final int MAX_ATTEMPTS = BACKOFF.size() + 1;

	private UUID notificationId;

	@Enumerated(EnumType.STRING)
	private MessageKind messageKind;

	private UUID sourceId;

	private UUID userId;

	@Enumerated(EnumType.STRING)
	private DeliveryChannel channel;

	private UUID deviceId;

	private UUID appointmentId;

	private Instant orderedAt;

	@Enumerated(EnumType.STRING)
	private DeliveryStatus status;

	private int attempts;

	private Instant dueAt;

	private Instant leaseUntil;

	private UUID claimId;

	private String destinationMasked;

	private String providerMessageId;

	private String lastError;

	private Instant createdAt;

	private Instant finishedAt;

	protected NotificationDelivery() {
	}

	private NotificationDelivery(Notification notification, DeliveryChannel channel, UUID deviceId, Instant orderedAt,
			Instant dueAt, Instant now) {
		this.notificationId = notification.getId();
		this.userId = notification.getUserId();
		this.channel = channel;
		this.deviceId = deviceId;
		this.appointmentId = notification.getAppointmentId();
		this.orderedAt = micros(orderedAt);
		this.status = DeliveryStatus.PENDING;
		this.dueAt = micros(dueAt);
		this.createdAt = micros(now);
	}

	/**
	 * @param orderedAt when the change it announces happened: deliveries of one appointment to one
	 * destination are sent in this order
	 * @param dueAt now; for reminders after quiet hours (decision 50)
	 */
	public static NotificationDelivery push(Notification notification, UUID deviceId, Instant orderedAt, Instant dueAt,
			Instant now) {
		return new NotificationDelivery(notification, DeliveryChannel.PUSH, Objects.requireNonNull(deviceId),
				orderedAt, dueAt, now);
	}

	/** @param dueAt now, or later during quiet hours (decisions 50, 59) */
	public static NotificationDelivery sms(Notification notification, Instant orderedAt, Instant dueAt, Instant now) {
		return new NotificationDelivery(notification, DeliveryChannel.SMS, null, orderedAt, dueAt, now);
	}

	private NotificationDelivery(MessageKind kind, UUID sourceId, UUID userId, Instant now) {
		this.messageKind = kind;
		this.sourceId = sourceId;
		this.userId = userId;
		this.channel = kind.channel();
		this.orderedAt = micros(now);
		this.status = DeliveryStatus.PENDING;
		this.dueAt = micros(now);
		this.createdAt = micros(now);
	}

	/**
	 * An account message, due now.
	 * @param userId {@code null} for an invitation
	 */
	public static NotificationDelivery accountMessage(MessageKind kind, UUID sourceId, UUID userId, Instant now) {
		return new NotificationDelivery(Objects.requireNonNull(kind), Objects.requireNonNull(sourceId), userId, now);
	}

	/** Whether every attempt is used up, e.g. when the last attempt's lease expired. */
	public boolean attemptsExhausted() {
		return attempts >= MAX_ATTEMPTS;
	}

	/**
	 * Starts an attempt: {@code SENDING} until the lease ends.
	 * @return the claim, which the result must name to be recorded
	 */
	public UUID claim(String destinationMasked, Instant now, Duration lease) {
		requireUnfinished();
		this.status = DeliveryStatus.SENDING;
		this.attempts++;
		this.claimId = Ids.newId();
		this.leaseUntil = micros(now.plus(lease));
		this.destinationMasked = destinationMasked;
		return claimId;
	}

	/** Whether the claim is still the current one (another worker may have taken over an expired lease). */
	public boolean isClaimedBy(UUID claimId) {
		return status == DeliveryStatus.SENDING && Objects.equals(this.claimId, claimId);
	}

	/** @param providerMessageId {@code null} if the provider returns none */
	public void submitted(String providerMessageId, Instant now) {
		this.providerMessageId = providerMessageId;
		this.lastError = null;
		finish(DeliveryStatus.SUBMITTED, now);
	}

	/** A failed attempt: retried after the backoff, or {@code FAILED} after the last attempt. */
	public void attemptFailed(String error, Instant now) {
		this.lastError = error;
		if (attemptsExhausted()) {
			finish(DeliveryStatus.FAILED, now);
		}
		else {
			this.status = DeliveryStatus.PENDING;
			this.dueAt = micros(now.plus(BACKOFF.get(Math.max(attempts, 1) - 1)));
			this.leaseUntil = null;
			this.claimId = null;
		}
	}

	/** Not retried, e.g. a token the provider reports as invalid. */
	public void failPermanently(String error, Instant now) {
		this.lastError = error;
		finish(DeliveryStatus.FAILED, now);
	}

	public void skip(String reason, Instant now) {
		this.lastError = reason;
		finish(DeliveryStatus.SKIPPED, now);
	}

	private void finish(DeliveryStatus finalStatus, Instant now) {
		requireUnfinished();
		this.status = finalStatus;
		this.leaseUntil = null;
		this.claimId = null;
		this.finishedAt = micros(now);
	}

	private void requireUnfinished() {
		if (status.finished()) {
			throw new IllegalStateException("Delivery " + getId() + " is already " + status);
		}
	}

	private static Instant micros(Instant instant) {
		return instant.truncatedTo(ChronoUnit.MICROS);
	}

	public UUID getNotificationId() {
		return notificationId;
	}

	public UUID getUserId() {
		return userId;
	}

	public DeliveryChannel getChannel() {
		return channel;
	}

	public UUID getDeviceId() {
		return deviceId;
	}

	public UUID getAppointmentId() {
		return appointmentId;
	}

	public Instant getOrderedAt() {
		return orderedAt;
	}

	public DeliveryStatus getStatus() {
		return status;
	}

	public int getAttempts() {
		return attempts;
	}

	/** {@code null} for a notification's delivery. */
	public MessageKind getMessageKind() {
		return messageKind;
	}

	public UUID getSourceId() {
		return sourceId;
	}

	public Instant getDueAt() {
		return dueAt;
	}

	public Instant getLeaseUntil() {
		return leaseUntil;
	}

	public String getDestinationMasked() {
		return destinationMasked;
	}

	public String getProviderMessageId() {
		return providerMessageId;
	}

	public String getLastError() {
		return lastError;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getFinishedAt() {
		return finishedAt;
	}

}

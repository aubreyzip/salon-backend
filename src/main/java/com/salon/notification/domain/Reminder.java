package com.salon.notification.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.salon.shared.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * A customer reminder for one appointment (ADR-0014 decision 46). Reconciled from the current
 * appointment after each change: scheduled for the current start, or cancelled. A reschedule
 * computes it again, also after it was sent for the old start.
 */
@Entity
@Table(name = "reminder")
public class Reminder extends BaseEntity {

	private UUID appointmentId;

	private UUID salonId;

	private UUID branchId;

	private UUID userId;

	@Enumerated(EnumType.STRING)
	private ReminderKind kind;

	@Enumerated(EnumType.STRING)
	private ReminderStatus status;

	private Instant startAt;

	private Instant dueAt;

	private String reason;

	private UUID notificationId;

	private Instant createdAt;

	private Instant updatedAt;

	protected Reminder() {
	}

	public Reminder(UUID appointmentId, UUID salonId, UUID branchId, UUID userId, ReminderKind kind, Instant now) {
		this.appointmentId = appointmentId;
		this.salonId = salonId;
		this.branchId = branchId;
		this.userId = userId;
		this.kind = kind;
		this.createdAt = micros(now);
	}

	/** Due at {@code dueAt} for this start. Keeps a sent or skipped reminder whose start is unchanged. */
	public void schedule(Instant startAt, Instant dueAt, Instant now) {
		Instant start = micros(startAt);
		if (status != null && status != ReminderStatus.CANCELLED && start.equals(this.startAt)) {
			return;
		}
		this.status = ReminderStatus.SCHEDULED;
		this.startAt = start;
		this.dueAt = micros(dueAt);
		this.reason = null;
		this.notificationId = null;
		touch(now);
	}

	/** Booked, confirmed or rescheduled less than 24 hours ahead: no reminder for this start. */
	public void skipFor(Instant startAt, String reason, Instant now) {
		Instant start = micros(startAt);
		if ((status == ReminderStatus.SKIPPED || status == ReminderStatus.SENT) && start.equals(this.startAt)) {
			return;
		}
		this.startAt = start;
		end(ReminderStatus.SKIPPED, reason, now);
	}

	/** The appointment is not (or no longer) confirmed. */
	public void cancel(Instant startAt, String reason, Instant now) {
		if (status == ReminderStatus.CANCELLED || status == ReminderStatus.SENT) {
			return;
		}
		this.startAt = micros(startAt);
		end(ReminderStatus.CANCELLED, reason, now);
	}

	/** At send time it no longer applied. */
	public void skip(String reason, Instant now) {
		requireScheduled();
		end(ReminderStatus.SKIPPED, reason, now);
	}

	public void sent(UUID notificationId, Instant now) {
		requireScheduled();
		this.notificationId = notificationId;
		this.status = ReminderStatus.SENT;
		touch(now);
	}

	private void end(ReminderStatus finalStatus, String reason, Instant now) {
		this.status = finalStatus;
		this.reason = reason;
		this.dueAt = null;
		touch(now);
	}

	private void requireScheduled() {
		if (status != ReminderStatus.SCHEDULED) {
			throw new IllegalStateException("Reminder " + getId() + " is " + status);
		}
	}

	private void touch(Instant now) {
		this.updatedAt = micros(now);
	}

	private static Instant micros(Instant instant) {
		return instant.truncatedTo(ChronoUnit.MICROS);
	}

	public UUID getAppointmentId() {
		return appointmentId;
	}

	public UUID getSalonId() {
		return salonId;
	}

	public UUID getBranchId() {
		return branchId;
	}

	public UUID getUserId() {
		return userId;
	}

	public ReminderKind getKind() {
		return kind;
	}

	public ReminderStatus getStatus() {
		return status;
	}

	public Instant getStartAt() {
		return startAt;
	}

	public Instant getDueAt() {
		return dueAt;
	}

	public String getReason() {
		return reason;
	}

	public UUID getNotificationId() {
		return notificationId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

}

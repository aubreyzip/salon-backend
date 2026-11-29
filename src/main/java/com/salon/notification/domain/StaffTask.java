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
 * An outstanding outcome for an ended appointment (ADR-0014 decisions 52, 61): open from two hours
 * after the end until {@code COMPLETED} or {@code NO_SHOW} is recorded. One per appointment
 * (kind {@code OUTCOME}, the only kind so far).
 */
@Entity
@Table(name = "staff_task")
public class StaffTask extends BaseEntity {

	private UUID appointmentId;

	private UUID salonId;

	private UUID branchId;

	private UUID staffId;

	private UUID userId;

	private String kind;

	@Enumerated(EnumType.STRING)
	private StaffTaskStatus status;

	private Instant startAt;

	private Instant endAt;

	private UUID notificationId;

	private Instant createdAt;

	private Instant closedAt;

	private String closeReason;

	protected StaffTask() {
	}

	/** @param userId the assigned staff member's account, {@code null} if they have none */
	public StaffTask(UUID appointmentId, UUID salonId, UUID branchId, UUID staffId, UUID userId, Instant startAt,
			Instant endAt, Instant now) {
		this.appointmentId = appointmentId;
		this.salonId = salonId;
		this.branchId = branchId;
		this.staffId = staffId;
		this.userId = userId;
		this.kind = "OUTCOME";
		this.status = StaffTaskStatus.OPEN;
		this.startAt = startAt;
		this.endAt = endAt;
		this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
	}

	public void notified(UUID notificationId) {
		this.notificationId = notificationId;
	}

	/** @param outcome {@code COMPLETED} or {@code NO_SHOW}; closing again changes nothing */
	public void close(String outcome, Instant now) {
		if (status == StaffTaskStatus.OPEN) {
			status = StaffTaskStatus.CLOSED;
			closeReason = outcome;
			closedAt = now.truncatedTo(ChronoUnit.MICROS);
		}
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

	public UUID getStaffId() {
		return staffId;
	}

	public UUID getUserId() {
		return userId;
	}

	public StaffTaskStatus getStatus() {
		return status;
	}

	public Instant getStartAt() {
		return startAt;
	}

	public Instant getEndAt() {
		return endAt;
	}

	public UUID getNotificationId() {
		return notificationId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getClosedAt() {
		return closedAt;
	}

	public String getCloseReason() {
		return closeReason;
	}

}

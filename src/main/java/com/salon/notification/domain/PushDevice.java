package com.salon.notification.domain;

import java.time.Instant;
import java.util.UUID;

import com.salon.shared.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * A device a user receives push notifications on (ADR-0014 decision 53). Registered and moved
 * between users by an upsert ({@code MyDevices}); the token is never logged or returned.
 */
@Entity
@Table(name = "push_device")
public class PushDevice extends BaseEntity {

	private UUID userId;

	private String applicationId;

	@Enumerated(EnumType.STRING)
	private PushPlatform platform;

	private String token;

	private boolean active;

	private Instant registeredAt;

	private Instant lastSeenAt;

	private Instant deactivatedAt;

	protected PushDevice() {
	}

	/** The provider reported the token as invalid: it is not used again until registered again. */
	public void deactivate(Instant now) {
		if (active) {
			active = false;
			deactivatedAt = now;
		}
	}

	public UUID getUserId() {
		return userId;
	}

	public String getApplicationId() {
		return applicationId;
	}

	public PushPlatform getPlatform() {
		return platform;
	}

	public String getToken() {
		return token;
	}

	public boolean isActive() {
		return active;
	}

	public Instant getRegisteredAt() {
		return registeredAt;
	}

	public Instant getLastSeenAt() {
		return lastSeenAt;
	}

	public Instant getDeactivatedAt() {
		return deactivatedAt;
	}

}

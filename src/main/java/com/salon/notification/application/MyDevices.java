package com.salon.notification.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.salon.notification.domain.NotificationErrors;
import com.salon.notification.domain.PushDevice;
import com.salon.notification.domain.PushDeviceRepository;
import com.salon.notification.domain.PushPlatform;
import com.salon.shared.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The signed-in user's push devices (ADR-0014 decision 53). A token is unique per application id;
 * registering it again refreshes it, or moves it to the signed-in user (shared devices), so the
 * previous user's notifications are no longer pushed to it. At most ten devices per user and
 * application stay active (decision 70). Tokens are never returned or logged.
 */
@Service
@Transactional
public class MyDevices {

	/** Active devices per user and application (decision 70); registering another deactivates the oldest. */
	static final int MAX_ACTIVE_PER_APPLICATION = 10;

	private final PushDeviceRepository devices;

	private final JdbcClient jdbc;

	private final Clock clock;

	MyDevices(PushDeviceRepository devices, JdbcClient jdbc, Clock clock) {
		this.devices = devices;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * @param registeredAt when this user registered the token (kept when it is refreshed)
	 * @param lastSeenAt the last registration or refresh
	 */
	public record DeviceView(UUID id, String applicationId, PushPlatform platform, Instant registeredAt,
			Instant lastSeenAt) {
	}

	/** Registers or refreshes a device: an upsert, so concurrent registrations of one token cannot collide. */
	public DeviceView register(UUID userId, String applicationId, PushPlatform platform, String token) {
		Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS));
		UUID id = jdbc.sql("""
				INSERT INTO push_device (id, user_id, application_id, platform, token, active, registered_at,
				                         last_seen_at, deactivated_at, version)
				VALUES (:id, :userId, :applicationId, :platform, :token, TRUE, :now, :now, NULL, 0)
				ON CONFLICT (application_id, token) DO UPDATE SET
				    registered_at = CASE WHEN push_device.user_id = EXCLUDED.user_id AND push_device.active
				                         THEN push_device.registered_at ELSE EXCLUDED.registered_at END,
				    user_id = EXCLUDED.user_id,
				    platform = EXCLUDED.platform,
				    active = TRUE,
				    last_seen_at = EXCLUDED.last_seen_at,
				    deactivated_at = NULL,
				    version = push_device.version + 1
				RETURNING id
				""")
			.param("id", Ids.newId())
			.param("userId", userId)
			.param("applicationId", applicationId)
			.param("platform", platform.name())
			.param("token", token)
			.param("now", now)
			.query(UUID.class)
			.single();
		// Decision 70: the least recently seen beyond the limit stop receiving pushes.
		jdbc.sql("""
				UPDATE push_device SET active = FALSE, deactivated_at = :now, version = version + 1
				WHERE id IN (SELECT id FROM push_device
				             WHERE user_id = :userId AND application_id = :applicationId AND active
				             ORDER BY last_seen_at DESC, id DESC
				             OFFSET :limit)
				""")
			.param("now", now)
			.param("userId", userId)
			.param("applicationId", applicationId)
			.param("limit", MAX_ACTIVE_PER_APPLICATION)
			.update();
		return view(devices.findById(id).orElseThrow());
	}

	/**
	 * Removes the device (e.g. on sign-out). Pending pushes to it are skipped.
	 * @throws com.salon.shared.ApiException {@code 404 DEVICE_NOT_FOUND}, also for other users' devices
	 */
	public void remove(UUID userId, UUID deviceId) {
		PushDevice device = devices.findByIdAndUserId(deviceId, userId).orElseThrow(NotificationErrors::deviceNotFound);
		devices.delete(device);
	}

	private static DeviceView view(PushDevice device) {
		return new DeviceView(device.getId(), device.getApplicationId(), device.getPlatform(), device.getRegisteredAt(),
				device.getLastSeenAt());
	}

}

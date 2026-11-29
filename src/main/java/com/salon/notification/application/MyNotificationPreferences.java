package com.salon.notification.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.salon.notification.domain.NotificationPreference;
import com.salon.notification.domain.NotificationPreferenceRepository;
import com.salon.shared.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Optional reminder preferences per external channel (ADR-0014 decisions 49, 58). Mandatory
 * transactional notifications (decision 44) cannot be turned off and have no preference; in-app
 * notifications are always created. Reminders themselves come with decision 46.
 */
@Service
@Transactional(readOnly = true)
public class MyNotificationPreferences {

	private final NotificationPreferenceRepository preferences;

	private final JdbcClient jdbc;

	private final Clock clock;

	MyNotificationPreferences(NotificationPreferenceRepository preferences, JdbcClient jdbc, Clock clock) {
		this.preferences = preferences;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * @param push reminders by push notification
	 * @param sms reminders by SMS, used only while the user has no active push device (decision 57)
	 */
	public record Reminders(boolean push, boolean sms) {
	}

	/** The defaults (decision 58) until the user saves their own. */
	public Reminders reminders(UUID userId) {
		return preferences.findByUserId(userId)
			.map(preference -> new Reminders(preference.isReminderPush(), preference.isReminderSms()))
			.orElse(new Reminders(NotificationPreference.DEFAULT_REMINDER_PUSH,
					NotificationPreference.DEFAULT_REMINDER_SMS));
	}

	/** An upsert, so concurrent first saves cannot collide. */
	@Transactional
	public Reminders saveReminders(UUID userId, Reminders reminders) {
		jdbc.sql("""
				INSERT INTO notification_preference (id, user_id, reminder_push, reminder_sms, updated_at, version)
				VALUES (:id, :userId, :push, :sms, :now, 0)
				ON CONFLICT (user_id) DO UPDATE SET
				    reminder_push = EXCLUDED.reminder_push,
				    reminder_sms = EXCLUDED.reminder_sms,
				    updated_at = EXCLUDED.updated_at,
				    version = notification_preference.version + 1
				""")
			.param("id", Ids.newId())
			.param("userId", userId)
			.param("push", reminders.push())
			.param("sms", reminders.sms())
			.param("now", Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS)))
			.update();
		return reminders;
	}

}

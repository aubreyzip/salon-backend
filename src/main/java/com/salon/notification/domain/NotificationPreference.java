package com.salon.notification.domain;

import java.time.Instant;
import java.util.UUID;

import com.salon.shared.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A user's optional reminder preferences per external channel (ADR-0014 decisions 49, 58).
 * Written by an upsert ({@code MyNotificationPreferences}); no row means the defaults.
 * Mandatory transactional notifications have no preference.
 */
@Entity
@Table(name = "notification_preference")
public class NotificationPreference extends BaseEntity {

	/** Decision 58: reminders by push are on. */
	public static final boolean DEFAULT_REMINDER_PUSH = true;

	/** Decision 58: SMS reminders are on, used only for users without a push device (decision 57). */
	public static final boolean DEFAULT_REMINDER_SMS = true;

	private UUID userId;

	private boolean reminderPush;

	private boolean reminderSms;

	private Instant updatedAt;

	protected NotificationPreference() {
	}

	public UUID getUserId() {
		return userId;
	}

	public boolean isReminderPush() {
		return reminderPush;
	}

	public boolean isReminderSms() {
		return reminderSms;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

}

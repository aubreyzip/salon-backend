package com.salon.notification.web;

import java.util.UUID;

import com.salon.notification.application.MyNotificationPreferences;
import com.salon.notification.application.MyNotificationPreferences.Reminders;
import com.salon.shared.CurrentUserId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Optional notification preferences of the signed-in user (ADR-0014 decisions 49, 58): reminders
 * per external channel. Appointment changes are always notified and are not listed here.
 */
@RestController
@RequestMapping("/api/v1/me/notification-preferences")
class MyNotificationPreferencesController {

	private final MyNotificationPreferences preferences;

	MyNotificationPreferencesController(MyNotificationPreferences preferences) {
		this.preferences = preferences;
	}

	@GetMapping
	Preferences get(@CurrentUserId UUID userId) {
		return Preferences.of(preferences.reminders(userId));
	}

	/** Replaces the preferences. */
	@PutMapping
	Preferences put(@CurrentUserId UUID userId, @Valid @RequestBody Preferences request) {
		return Preferences.of(preferences.saveReminders(userId,
				new Reminders(request.reminders().push(), request.reminders().sms())));
	}

	record Preferences(@NotNull @Valid ReminderChannels reminders) {

		static Preferences of(Reminders reminders) {
			return new Preferences(new ReminderChannels(reminders.push(), reminders.sms()));
		}

	}

	/** @param sms used only while the user has no active push device (decision 57) */
	record ReminderChannels(@NotNull Boolean push, @NotNull Boolean sms) {
	}

}

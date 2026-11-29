package com.salon.notification;

import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code /api/v1/me/notification-preferences} (ADR-0014 decisions 49, 58): reminder channels. */
@IntegrationTest
class NotificationPreferencesIntegrationTests {

	private static final String PREFERENCES = "/api/v1/me/notification-preferences";

	@Autowired
	TestApi api;

	@Test
	void defaultsUntilTheUserSavesTheirOwn() throws Exception {
		TestUser user = api.signUp("Preference User");
		TestUser other = api.signUp("Other Preference User");
		api.get(user.accessToken(), PREFERENCES)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reminders.push").value(true))
			.andExpect(jsonPath("$.reminders.sms").value(true));

		api.put(user.accessToken(), PREFERENCES, "{\"reminders\": {\"push\": false, \"sms\": true}}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reminders.push").value(false))
			.andExpect(jsonPath("$.reminders.sms").value(true));
		api.put(user.accessToken(), PREFERENCES, "{\"reminders\": {\"push\": false, \"sms\": false}}")
			.andExpect(status().isOk());

		api.get(user.accessToken(), PREFERENCES)
			.andExpect(jsonPath("$.reminders.push").value(false))
			.andExpect(jsonPath("$.reminders.sms").value(false));
		api.get(other.accessToken(), PREFERENCES)
			.andExpect(jsonPath("$.reminders.push").value(true))
			.andExpect(jsonPath("$.reminders.sms").value(true));
	}

	@Test
	void incompletePreferencesAreRejected() throws Exception {
		TestUser user = api.signUp("Incomplete Preference User");
		api.put(user.accessToken(), PREFERENCES, "{}").andExpect(status().isBadRequest());
		api.put(user.accessToken(), PREFERENCES, "{\"reminders\": {\"push\": true}}")
			.andExpect(status().isBadRequest());
		api.get(user.accessToken(), PREFERENCES).andExpect(jsonPath("$.reminders.push").value(true));
	}

	@Test
	void requiresAuthentication() throws Exception {
		api.get(null, PREFERENCES).andExpect(status().isUnauthorized());
		api.put(null, PREFERENCES, "{\"reminders\": {\"push\": true, \"sms\": true}}")
			.andExpect(status().isUnauthorized());
	}

}

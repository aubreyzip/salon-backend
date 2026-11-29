package com.salon.notification;

import java.util.UUID;

import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.notification.domain.PushDevice;
import com.salon.notification.domain.PushDeviceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import static com.salon.TestApi.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code /api/v1/me/devices} (ADR-0014 decision 53): register, refresh, move between users, remove. */
@IntegrationTest
class MyDevicesIntegrationTests {

	private static final String DEVICES = "/api/v1/me/devices";

	@Autowired
	TestApi api;

	@Autowired
	PushDeviceRepository devices;

	@Test
	void registeringAgainRefreshesTheSameDevice() throws Exception {
		TestUser user = api.signUp("Device Owner");
		String token = UUID.randomUUID().toString();

		String id = read(register(user, "com.salon.customer", "ANDROID", token).andExpect(status().isOk())
			.andExpect(jsonPath("$.applicationId").value("com.salon.customer"))
			.andExpect(jsonPath("$.platform").value("ANDROID"))
			.andExpect(jsonPath("$.registeredAt").exists())
			.andExpect(jsonPath("$").value(not(hasKey("token")))), "$.id");
		PushDevice first = devices.findById(UUID.fromString(id)).orElseThrow();

		register(user, "com.salon.customer", "ANDROID", token).andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.registeredAt").value(first.getRegisteredAt().toString()));

		PushDevice refreshed = devices.findById(UUID.fromString(id)).orElseThrow();
		assertThat(refreshed.getLastSeenAt()).isAfterOrEqualTo(first.getLastSeenAt());
		assertThat(refreshed.getUserId()).isEqualTo(user.id());
		assertThat(refreshed.isActive()).isTrue();

		// The same token in another app is another device (decision 53).
		String other = read(register(user, "com.salon.staff", "ANDROID", token).andExpect(status().isOk()), "$.id");
		assertThat(other).isNotEqualTo(id);
	}

	@Test
	void aTokenRegisteredByAnotherUserMovesToThem() throws Exception {
		TestUser first = api.signUp("First Device User");
		TestUser second = api.signUp("Second Device User");
		String token = UUID.randomUUID().toString();
		String id = read(register(first, "com.salon.customer", "IOS", token), "$.id");

		register(second, "com.salon.customer", "IOS", token).andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id));

		assertThat(devices.findById(UUID.fromString(id)).orElseThrow().getUserId()).isEqualTo(second.id());
		api.delete(first.accessToken(), DEVICES + "/" + id)
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));
		api.delete(second.accessToken(), DEVICES + "/" + id).andExpect(status().isNoContent());
		api.delete(second.accessToken(), DEVICES + "/" + id).andExpect(status().isNotFound());
		assertThat(devices.findById(UUID.fromString(id))).isEmpty();
	}

	@Test
	void atMostTenDevicesPerApplicationStayActive() throws Exception {
		TestUser user = api.signUp("Many Devices User");
		String first = read(register(user, "com.salon.customer", "ANDROID", UUID.randomUUID().toString()), "$.id");
		for (int i = 0; i < 10; i++) {
			register(user, "com.salon.customer", "ANDROID", UUID.randomUUID().toString()).andExpect(status().isOk());
		}
		register(user, "com.salon.staff", "ANDROID", UUID.randomUUID().toString()).andExpect(status().isOk());

		// Decision 70: the least recently seen one is deactivated; other applications are counted apart.
		assertThat(devices.findByUserIdAndActiveTrue(user.id())).hasSize(11)
			.noneMatch(device -> device.getId().toString().equals(first));
		assertThat(devices.findById(UUID.fromString(first)).orElseThrow().getDeactivatedAt()).isNotNull();

		// Registering it again makes it the most recent: the next oldest is deactivated instead.
		register(user, "com.salon.customer", "ANDROID", devices.findById(UUID.fromString(first)).orElseThrow().getToken())
			.andExpect(status().isOk());
		assertThat(devices.findById(UUID.fromString(first)).orElseThrow().isActive()).isTrue();
		assertThat(devices.findByUserIdAndActiveTrue(user.id())).hasSize(11);
	}

	@Test
	void invalidRegistrationsAreRejected() throws Exception {
		TestUser user = api.signUp("Invalid Device User");
		register(user, "com.salon.customer", "WINDOWS", "token").andExpect(status().isBadRequest());
		register(user, "not an app id!", "IOS", "token").andExpect(status().isBadRequest());
		register(user, "com.salon.customer", "IOS", " ").andExpect(status().isBadRequest());
		register(user, "com.salon.customer", "IOS", "x".repeat(4097)).andExpect(status().isBadRequest());
		api.put(user.accessToken(), DEVICES, "{}").andExpect(status().isBadRequest());
	}

	@Test
	void requiresAuthentication() throws Exception {
		api.put(null, DEVICES, "{\"applicationId\": \"a\", \"platform\": \"IOS\", \"token\": \"t\"}")
			.andExpect(status().isUnauthorized());
		api.delete(null, DEVICES + "/" + UUID.randomUUID()).andExpect(status().isUnauthorized());
	}

	private ResultActions register(TestUser user, String applicationId, String platform, String token) throws Exception {
		return api.put(user.accessToken(), DEVICES, """
				{"applicationId": "%s", "platform": "%s", "token": "%s"}
				""".formatted(applicationId, platform, token));
	}

}

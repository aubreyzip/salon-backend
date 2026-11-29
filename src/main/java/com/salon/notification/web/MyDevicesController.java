package com.salon.notification.web;

import java.util.UUID;

import com.salon.notification.application.MyDevices;
import com.salon.notification.application.MyDevices.DeviceView;
import com.salon.notification.domain.PushPlatform;
import com.salon.shared.CurrentUserId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Push devices of the signed-in user (ADR-0014 decision 53). Apps call {@code PUT} on every start
 * and whenever the provider issues a new token, and {@code DELETE} on sign-out.
 */
@RestController
@RequestMapping("/api/v1/me/devices")
class MyDevicesController {

	private final MyDevices devices;

	MyDevicesController(MyDevices devices) {
		this.devices = devices;
	}

	/**
	 * Registers or refreshes a device. Idempotent; a token already registered by another user moves
	 * to the caller.
	 */
	@PutMapping
	DeviceView register(@CurrentUserId UUID userId, @Valid @RequestBody RegisterDevice request) {
		return devices.register(userId, request.applicationId(), request.platform(), request.token());
	}

	/** Other users' devices are {@code 404 DEVICE_NOT_FOUND}. */
	@DeleteMapping("/{deviceId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void remove(@CurrentUserId UUID userId, @PathVariable UUID deviceId) {
		devices.remove(userId, deviceId);
	}

	/**
	 * @param applicationId the app's identifier, e.g. its bundle id
	 * @param token the provider's device token; never logged
	 */
	record RegisterDevice(
			@NotBlank @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*") String applicationId,
			@NotNull PushPlatform platform, @NotBlank @Size(max = 4096) String token) {

		@Override
		public String toString() {
			return "RegisterDevice[applicationId=" + applicationId + ", platform=" + platform + "]";
		}

	}

}

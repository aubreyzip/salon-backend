package com.salon.messaging;

import java.util.Map;

/**
 * @param idempotencyKey stable across retries of the same delivery; passed to providers that
 * support one
 * @param applicationId the app the token belongs to (ADR-0014 decision 53)
 * @param platform e.g. {@code IOS}, {@code ANDROID}
 * @param token the device token; never logged unmasked
 * @param data small key-value payload for the app (ids only, no personal data)
 */
public record PushMessage(String idempotencyKey, String applicationId, String platform, String token, String title,
		String body, Map<String, String> data) {

	@Override
	public String toString() {
		return "PushMessage[idempotencyKey=" + idempotencyKey + ", applicationId=" + applicationId + ", platform="
				+ platform + "]";
	}

}

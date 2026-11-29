package com.salon.messaging;

/**
 * Sends push notifications through the configured provider ({@code salon.messaging.push.provider};
 * ADR-0014 decision 43: no provider is chosen yet). Called outside any transaction, by the
 * notification delivery worker only.
 * <p>
 * Transient failures (provider unavailable, timeouts) are thrown and retried by the caller.
 */
public interface PushGateway {

	/**
	 * @return {@link PushResult.Submitted} when the provider accepted it (not "delivered": that is
	 * the strongest claim a push provider allows, decision 45), or {@link PushResult.InvalidToken}
	 * when the provider reports the token as no longer valid
	 */
	PushResult send(PushMessage message);

}

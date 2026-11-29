package com.salon.messaging;

/** The provider's answer to a push submission ({@link PushGateway}). */
public sealed interface PushResult {

	/** Accepted by the provider. Says nothing about delivery to the device. */
	record Submitted(String providerMessageId) implements PushResult {
	}

	/** The provider reports the token as unregistered or invalid: the device must not be used again. */
	record InvalidToken() implements PushResult {
	}

}

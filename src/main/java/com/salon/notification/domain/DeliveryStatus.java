package com.salon.notification.domain;

/** A delivery's state (ADR-0014, delivery tracking). */
public enum DeliveryStatus {

	/** Waiting until it is due: new, or after a failed attempt (backoff). */
	PENDING,

	/** Claimed by a worker under a lease; taken over again when the lease expires. */
	SENDING,

	/** Accepted by the provider. The strongest status a push can reach (decision 45). */
	SUBMITTED,

	/** Confirmed by a provider receipt (e.g. an SMS delivery report). Not set by anything yet. */
	DELIVERED,

	/** Given up: all attempts failed, or the provider rejected the destination. */
	FAILED,

	/** Not sent, because it no longer applied (inactive account, device gone, no verified phone). */
	SKIPPED;

	public boolean finished() {
		return this != PENDING && this != SENDING;
	}

}

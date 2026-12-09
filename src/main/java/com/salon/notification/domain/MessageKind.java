package com.salon.notification.domain;

/**
 * Account messages delivered through the outbox (ADR-0011): they have no in-app notification, and
 * their text (with a code or token minted at send time) comes from the module that owns them.
 */
public enum MessageKind {

	EMAIL_VERIFICATION(DeliveryChannel.EMAIL), PASSWORD_RESET(DeliveryChannel.EMAIL),
	PHONE_VERIFICATION(DeliveryChannel.SMS), DUPLICATE_REGISTRATION(DeliveryChannel.EMAIL),
	STAFF_INVITATION(DeliveryChannel.EMAIL);

	private final DeliveryChannel channel;

	MessageKind(DeliveryChannel channel) {
		this.channel = channel;
	}

	public DeliveryChannel channel() {
		return channel;
	}

}

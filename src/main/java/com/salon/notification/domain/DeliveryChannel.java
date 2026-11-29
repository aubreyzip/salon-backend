package com.salon.notification.domain;

/** External channels (ADR-0014 decision 45). In-app is not a delivery: the notification itself is. */
public enum DeliveryChannel {

	PUSH, SMS

}

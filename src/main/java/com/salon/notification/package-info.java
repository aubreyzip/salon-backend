/**
 * Notifications (ADR-0014, ADR-0011): turns domain events into persistent in-app notifications and
 * their push and SMS deliveries through the two-stage outbox (listener, then the delivery worker
 * outside transactions). Also holds the users' push devices and reminder preferences. Nothing
 * depends on this module.
 * <p>
 * Appointment notifications are built from the immutable history entry each
 * {@link com.salon.booking.AppointmentEvent} names (decision 56), for the recipients of the matrix
 * in decision 44.
 */
package com.salon.notification;

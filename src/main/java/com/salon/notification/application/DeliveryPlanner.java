package com.salon.notification.application;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationDelivery;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.notification.domain.PushDevice;
import com.salon.notification.domain.PushDeviceRepository;
import com.salon.salons.BranchInfo;
import com.salon.salons.SalonDirectory;
import org.springframework.stereotype.Component;

/**
 * Creates the external deliveries of a new notification ({@link DeliveryRules}), in the caller's
 * transaction. The delivery worker sends them.
 */
@Component
class DeliveryPlanner {

	private final NotificationDeliveryRepository deliveries;

	private final PushDeviceRepository devices;

	private final SalonDirectory salons;

	DeliveryPlanner(NotificationDeliveryRepository deliveries, PushDeviceRepository devices, SalonDirectory salons) {
		this.deliveries = deliveries;
		this.devices = devices;
		this.salons = salons;
	}

	/**
	 * An appointment change: pushed now to every active device; SMS per decisions 57 and 68, after
	 * quiet hours per decision 59.
	 * @param orderedAt when the change happened (deliveries of an appointment go out in that order)
	 * @return how many deliveries were created
	 */
	int planChange(Notification notification, DeliveryRules.Sms sms, Instant urgencyStart, Instant orderedAt,
			Instant now) {
		List<PushDevice> active = devices.findByUserIdAndActiveTrue(notification.getUserId());
		for (PushDevice device : active) {
			deliveries.save(NotificationDelivery.push(notification, device.getId(), orderedAt, now, now));
		}
		if (!DeliveryRules.sendsSms(sms, !active.isEmpty())) {
			return active.size();
		}
		Instant dueAt = DeliveryRules.smsDueAt(now, urgencyStart, zone(notification));
		deliveries.save(NotificationDelivery.sms(notification, orderedAt, dueAt, now));
		return active.size() + 1;
	}

	/**
	 * A reminder (decisions 46, 49, 50, 57, 58): pushed if the user wants push reminders; by SMS if
	 * they want SMS reminders and have no active push device. Neither goes out during quiet hours.
	 */
	int planReminder(Notification notification, MyNotificationPreferences.Reminders preferences, Instant now) {
		Instant dueAt = DeliveryRules.nextAllowed(now, zone(notification));
		List<PushDevice> active = devices.findByUserIdAndActiveTrue(notification.getUserId());
		int created = 0;
		if (preferences.push()) {
			for (PushDevice device : active) {
				deliveries.save(NotificationDelivery.push(notification, device.getId(), now, dueAt, now));
				created++;
			}
		}
		if (preferences.sms() && active.isEmpty()) {
			deliveries.save(NotificationDelivery.sms(notification, now, dueAt, now));
			created++;
		}
		return created;
	}

	/** Tasks and summaries for staff and desk: pushed, outside quiet hours (decision 50); never by SMS (57). */
	int planNonUrgent(Notification notification, Instant now) {
		Instant dueAt = DeliveryRules.nextAllowed(now, zone(notification));
		List<PushDevice> active = devices.findByUserIdAndActiveTrue(notification.getUserId());
		for (PushDevice device : active) {
			deliveries.save(NotificationDelivery.push(notification, device.getId(), now, dueAt, now));
		}
		return active.size();
	}

	private ZoneId zone(Notification notification) {
		UUID salonId = notification.getSalonId();
		UUID branchId = notification.getBranchId();
		if (salonId == null || branchId == null) {
			return NotificationTexts.DEFAULT_ZONE;
		}
		return salons.findBranch(salonId, branchId).map(BranchInfo::timeZone).orElse(NotificationTexts.DEFAULT_ZONE);
	}

}

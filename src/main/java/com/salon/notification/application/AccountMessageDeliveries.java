package com.salon.notification.application;

import java.time.Clock;
import java.util.UUID;

import com.salon.identity.AccountMessageRequested;
import com.salon.notification.domain.MessageKind;
import com.salon.notification.domain.NotificationDelivery;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.salons.StaffInvitationIssued;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;

/**
 * Stage 1 of the outbox for account messages (ADR-0011): after the requesting transaction has
 * committed, creates one delivery per code or invitation, due now. The {@link DeliveryWorker}
 * builds the message and mints its secret when it sends it. Idempotent: a redelivered event finds
 * its delivery (backed by a unique index on kind and source).
 */
@Service
class AccountMessageDeliveries {

	private final NotificationDeliveryRepository deliveries;

	private final Clock clock;

	AccountMessageDeliveries(NotificationDeliveryRepository deliveries, Clock clock) {
		this.deliveries = deliveries;
		this.clock = clock;
	}

	@ApplicationModuleListener
	void onAccountMessageRequested(AccountMessageRequested event) {
		create(MessageKind.valueOf(event.kind().name()), event.sourceId(), event.userId());
	}

	@ApplicationModuleListener
	void onStaffInvitationIssued(StaffInvitationIssued event) {
		create(MessageKind.STAFF_INVITATION, event.invitationId(), null);
	}

	private void create(MessageKind kind, UUID sourceId, UUID userId) {
		if (!deliveries.existsByMessageKindAndSourceId(kind, sourceId)) {
			deliveries.save(NotificationDelivery.accountMessage(kind, sourceId, userId, clock.instant()));
		}
	}

}

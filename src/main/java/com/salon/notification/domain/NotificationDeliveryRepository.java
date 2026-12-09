package com.salon.notification.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

/** The worker claims due deliveries with SQL ({@code FOR UPDATE SKIP LOCKED}, {@code DeliveryWorker}). */
public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, UUID> {

	/** Locks the row while an attempt's result is recorded. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT d FROM NotificationDelivery d WHERE d.id = :id")
	Optional<NotificationDelivery> findByIdForUpdate(UUID id);

	boolean existsByMessageKindAndSourceId(MessageKind kind, UUID sourceId);

	List<NotificationDelivery> findByNotificationId(UUID notificationId);

	List<NotificationDelivery> findByUserId(UUID userId);

}

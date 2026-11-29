package com.salon.notification.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** User-scoped: the API loads devices by {@code (id, userId)}. */
public interface PushDeviceRepository extends JpaRepository<PushDevice, UUID> {

	Optional<PushDevice> findByIdAndUserId(UUID id, UUID userId);

	List<PushDevice> findByUserIdAndActiveTrue(UUID userId);

	Optional<PushDevice> findByApplicationIdAndToken(String applicationId, String token);

}

package com.salon.notification.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Created and closed under a per-appointment advisory lock ({@code StaffTasks}). */
public interface StaffTaskRepository extends JpaRepository<StaffTask, UUID> {

	Optional<StaffTask> findByAppointmentId(UUID appointmentId);

	@Query("SELECT t.appointmentId FROM StaffTask t WHERE t.appointmentId IN :appointmentIds")
	List<UUID> findAppointmentIdsIn(Collection<UUID> appointmentIds);

	long countBySalonIdAndBranchIdAndStatusAndCreatedAtBefore(UUID salonId, UUID branchId, StaffTaskStatus status,
			Instant createdBefore);

}

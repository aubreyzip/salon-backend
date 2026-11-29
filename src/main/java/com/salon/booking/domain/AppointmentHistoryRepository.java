package com.salon.booking.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AppointmentHistoryRepository extends JpaRepository<AppointmentHistoryEntry, UUID> {

	List<AppointmentHistoryEntry> findByAppointmentIdOrderByOccurredAtAsc(UUID appointmentId);

	/** When the latest of these actions happened, or {@code null}. */
	@Query("SELECT max(e.occurredAt) FROM AppointmentHistoryEntry e WHERE e.appointmentId = :appointmentId "
			+ "AND e.action IN :actions")
	Instant findLastOccurredAt(UUID appointmentId, Collection<HistoryAction> actions);

}

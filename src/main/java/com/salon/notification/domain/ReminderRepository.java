package com.salon.notification.domain;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Reconciliation serializes per appointment; the send job claims due rows with SQL ({@code SKIP LOCKED}). */
public interface ReminderRepository extends JpaRepository<Reminder, UUID> {

	Optional<Reminder> findByAppointmentIdAndKind(UUID appointmentId, ReminderKind kind);

}

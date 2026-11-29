package com.salon.booking.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.salon.booking.AppointmentStates;
import com.salon.booking.domain.Appointment;
import com.salon.booking.domain.AppointmentHistoryRepository;
import com.salon.booking.domain.AppointmentRepository;
import com.salon.booking.domain.HistoryAction;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class BookingAppointmentStates implements AppointmentStates {

	private static final List<HistoryAction> SCHEDULING = List.of(HistoryAction.BOOKED, HistoryAction.CONFIRMED,
			HistoryAction.RESCHEDULED);

	private final AppointmentRepository appointments;

	private final AppointmentHistoryRepository history;

	BookingAppointmentStates(AppointmentRepository appointments, AppointmentHistoryRepository history) {
		this.appointments = appointments;
		this.history = history;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<Current> find(UUID appointmentId) {
		return appointments.findById(appointmentId).map(this::current);
	}

	private Current current(Appointment appointment) {
		Instant lastScheduledAt = history.findLastOccurredAt(appointment.getId(), SCHEDULING);
		return new Current(appointment.getId(), appointment.getSalonId(), appointment.getBranchId(),
				appointment.getCustomerUserId(), appointment.getStatus().name(), appointment.getStartAt(),
				lastScheduledAt == null ? appointment.getCreatedAt() : lastScheduledAt);
	}

}

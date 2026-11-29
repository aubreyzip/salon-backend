package com.salon.booking.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.salon.booking.AppointmentStates;
import com.salon.booking.domain.Appointment;
import com.salon.booking.domain.AppointmentHistoryRepository;
import com.salon.booking.domain.AppointmentRepository;
import com.salon.booking.domain.HistoryAction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class BookingAppointmentStates implements AppointmentStates {

	private static final List<HistoryAction> SCHEDULING = List.of(HistoryAction.BOOKED, HistoryAction.CONFIRMED,
			HistoryAction.RESCHEDULED);

	private final AppointmentRepository appointments;

	private static final UUID FIRST = new UUID(0, 0);

	private final AppointmentHistoryRepository history;

	private final JdbcClient jdbc;

	BookingAppointmentStates(AppointmentRepository appointments, AppointmentHistoryRepository history,
			JdbcClient jdbc) {
		this.appointments = appointments;
		this.history = history;
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<Current> find(UUID appointmentId) {
		return appointments.findById(appointmentId).map(this::current);
	}

	@Override
	@Transactional(readOnly = true)
	public List<AwaitingOutcome> findAwaitingOutcome(Instant endedAfter, Instant endedBefore, Instant afterEnd,
			UUID afterId, int limit) {
		Instant pageEnd = afterEnd == null ? endedAfter : afterEnd;
		UUID pageId = afterId == null ? FIRST : afterId;
		return jdbc.sql("""
				SELECT id, salon_id, branch_id, staff_id, start_at, end_at FROM appointment
				WHERE status = 'CONFIRMED' AND end_at > :endedAfter AND end_at <= :endedBefore
				  AND (end_at, id) > (:pageEnd, :pageId)
				ORDER BY end_at, id
				LIMIT :limit
				""")
			.param("endedAfter", Timestamp.from(endedAfter))
			.param("endedBefore", Timestamp.from(endedBefore))
			.param("pageEnd", Timestamp.from(pageEnd))
			.param("pageId", pageId)
			.param("limit", limit)
			.query((rs, row) -> new AwaitingOutcome(rs.getObject("id", UUID.class), rs.getObject("salon_id", UUID.class),
					rs.getObject("branch_id", UUID.class), rs.getObject("staff_id", UUID.class),
					rs.getTimestamp("start_at").toInstant(), rs.getTimestamp("end_at").toInstant()))
			.list();
	}

	private Current current(Appointment appointment) {
		Instant lastScheduledAt = history.findLastOccurredAt(appointment.getId(), SCHEDULING);
		return new Current(appointment.getId(), appointment.getSalonId(), appointment.getBranchId(),
				appointment.getCustomerUserId(), appointment.getStatus().name(), appointment.getStartAt(),
				lastScheduledAt == null ? appointment.getCreatedAt() : lastScheduledAt);
	}

}

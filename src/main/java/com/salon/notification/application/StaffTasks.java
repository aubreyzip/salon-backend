package com.salon.notification.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.salon.booking.AppointmentEvent;
import com.salon.booking.AppointmentStates;
import com.salon.booking.AppointmentStates.AwaitingOutcome;
import com.salon.identity.UserDirectory;
import com.salon.identity.UserSummary;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationKind;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.StaffTask;
import com.salon.notification.domain.StaffTaskRepository;
import com.salon.notification.domain.StaffTaskStatus;
import com.salon.salons.BranchInfo;
import com.salon.salons.SalonDirectory;
import com.salon.salons.SalonMembership;
import com.salon.salons.SalonPermission;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Staff outcome tasks and the desk's daily summary (ADR-0014 decisions 52, 61, 62).
 * <ul>
 * <li>{@link #createDueTasks()}: every {@code CONFIRMED} appointment whose end was two hours ago
 * gets an open task, and the assigned staff member (if an active member with an account) an
 * in-app notification, pushed outside quiet hours.</li>
 * <li>Recording {@code COMPLETED} or {@code NO_SHOW} closes it (the listener below).</li>
 * <li>{@link #sendDailySummaries()}: from 09:00 branch time, the branch's desk members
 * ({@code APPOINTMENT_MANAGE_ANY}, receptionists included) get the count of tasks open since
 * before 09:00, once a day, if there are any.</li>
 * </ul>
 * Creation and closing of one appointment's task are serialized with an advisory lock, and the
 * status is checked again under it, so an outcome recorded meanwhile never leaves an open task.
 * Scheduling is in {@code NotificationScheduler}; tests call the jobs directly.
 */
@Service
public class StaffTasks {

	/** Decision 61: the task appears two hours after the appointment's end. */
	static final Duration GRACE = Duration.ofHours(2);

	/** How far back a run looks: covers a job outage of up to two days. */
	static final Duration LOOKBACK = Duration.ofHours(48);

	/** Decision 61: the summary goes out at 09:00 branch time. */
	static final LocalTime SUMMARY_AT = LocalTime.of(9, 0);

	static final int PAGE_SIZE = 100;

	private final AppointmentStates appointments;

	private final StaffTaskRepository tasks;

	private final NotificationRepository notifications;

	private final DeliveryPlanner planner;

	private final SalonDirectory salons;

	private final UserDirectory users;

	private final JdbcClient jdbc;

	private final TransactionTemplate transactions;

	private final Clock clock;

	StaffTasks(AppointmentStates appointments, StaffTaskRepository tasks, NotificationRepository notifications,
			DeliveryPlanner planner, SalonDirectory salons, UserDirectory users, JdbcClient jdbc,
			PlatformTransactionManager transactionManager, Clock clock) {
		this.appointments = appointments;
		this.tasks = tasks;
		this.notifications = notifications;
		this.planner = planner;
		this.salons = salons;
		this.users = users;
		this.jdbc = jdbc;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	/** @return how many tasks were created */
	public int createDueTasks() {
		Instant now = clock.instant();
		Instant endedBefore = now.minus(GRACE);
		Instant endedAfter = endedBefore.minus(LOOKBACK);
		int created = 0;
		Instant afterEnd = null;
		UUID afterId = null;
		List<AwaitingOutcome> page;
		do {
			page = appointments.findAwaitingOutcome(endedAfter, endedBefore, afterEnd, afterId, PAGE_SIZE);
			if (page.isEmpty()) {
				break;
			}
			Set<UUID> tasked = new HashSet<>(
					tasks.findAppointmentIdsIn(page.stream().map(AwaitingOutcome::id).toList()));
			for (AwaitingOutcome appointment : page) {
				if (!tasked.contains(appointment.id())
						&& Boolean.TRUE.equals(transactions.execute(status -> create(appointment, now)))) {
					created++;
				}
			}
			afterEnd = page.getLast().endAt();
			afterId = page.getLast().id();
		}
		while (page.size() == PAGE_SIZE);
		return created;
	}

	private boolean create(AwaitingOutcome appointment, Instant now) {
		AdvisoryLocks.lock(jdbc, appointment.id());
		if (tasks.findByAppointmentId(appointment.id()).isPresent()
				|| !appointments.find(appointment.id()).map(c -> "CONFIRMED".equals(c.status())).orElse(false)) {
			return false;
		}
		UUID userId = salons.findActiveMember(appointment.salonId(), appointment.staffId())
			.map(SalonMembership::userId)
			.filter(id -> users.find(id).map(UserSummary::active).orElse(false))
			.orElse(null);
		StaffTask task = new StaffTask(appointment.id(), appointment.salonId(), appointment.branchId(),
				appointment.staffId(), userId, appointment.startAt(), appointment.endAt(), now);
		if (userId != null) {
			Notification notification = notifications.save(Notification.forAppointment(userId,
					NotificationKind.STAFF_OUTCOME_NEEDED, task.getId(), appointment.salonId(), appointment.branchId(),
					appointment.id(), appointment.startAt(), null, null, now));
			planner.planNonUrgent(notification, now);
			task.notified(notification.getId());
		}
		tasks.save(task);
		return true;
	}

	/** Closes the task when the outcome is recorded (decision 52). */
	@ApplicationModuleListener
	void on(AppointmentEvent event) {
		String outcome = event instanceof AppointmentEvent.Completed ? "COMPLETED"
				: event instanceof AppointmentEvent.NoShow ? "NO_SHOW" : null;
		if (outcome != null) {
			AdvisoryLocks.lock(jdbc, event.appointmentId());
			tasks.findByAppointmentId(event.appointmentId()).ifPresent(task -> task.close(outcome, clock.instant()));
		}
	}

	/** @return how many summary notifications were created */
	public int sendDailySummaries() {
		return sendDailySummaries(clock.instant());
	}

	/**
	 * @param now the run time: the summary depends on the branch's local time (tests pass a fixed one)
	 * @return how many summary notifications were created
	 */
	public int sendDailySummaries(Instant now) {
		List<Branch> branches = jdbc.sql("SELECT DISTINCT salon_id, branch_id FROM staff_task WHERE status = 'OPEN'")
			.query((rs, row) -> new Branch(rs.getObject("salon_id", UUID.class), rs.getObject("branch_id", UUID.class)))
			.list();
		int created = 0;
		for (Branch branch : branches) {
			Integer sent = transactions.execute(status -> summarize(branch, now));
			created += sent == null ? 0 : sent;
		}
		return created;
	}

	private int summarize(Branch branch, Instant now) {
		Optional<ZoneId> zone = salons.findBranch(branch.salonId(), branch.branchId()).map(BranchInfo::timeZone);
		if (zone.isEmpty()) {
			return 0;
		}
		ZonedDateTime local = now.atZone(zone.get());
		if (local.toLocalTime().isBefore(SUMMARY_AT) || DeliveryRules.isQuiet(now, zone.get())) {
			return 0;
		}
		LocalDate today = local.toLocalDate();
		Instant summaryTime = today.atTime(SUMMARY_AT).atZone(zone.get()).toInstant();
		AdvisoryLocks.lock(jdbc, branch.branchId());
		// What was outstanding at 09:00; tasks that appear later in the day wait for tomorrow's summary.
		long open = tasks.countBySalonIdAndBranchIdAndStatusAndCreatedAtBefore(branch.salonId(), branch.branchId(),
				StaffTaskStatus.OPEN, summaryTime);
		if (open == 0) {
			return 0;
		}
		UUID source = UUID.nameUUIDFromBytes(
				("outcome-summary:" + branch.branchId() + ":" + today).getBytes(StandardCharsets.UTF_8));
		Set<UUID> desk = salons
			.findMembersWith(branch.salonId(), branch.branchId(), SalonPermission.APPOINTMENT_MANAGE_ANY)
			.stream()
			.map(SalonMembership::userId)
			.collect(Collectors.toSet());
		int created = 0;
		for (UserSummary user : users.findAll(desk)) {
			if (user.active() && !notifications.existsBySourceIdAndUserIdAndKind(source, user.id(),
					NotificationKind.DESK_OUTCOMES_SUMMARY)) {
				Notification notification = notifications.save(Notification.forBranch(user.id(),
						NotificationKind.DESK_OUTCOMES_SUMMARY, source, branch.salonId(), branch.branchId(),
						Math.toIntExact(open), now));
				planner.planNonUrgent(notification, now);
				created++;
			}
		}
		return created;
	}

	private record Branch(UUID salonId, UUID branchId) {
	}

}

package com.salon.notification;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.RecordingMessagingConfiguration.RecordingPushGateway;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.notification.application.DeliveryWorker;
import com.salon.notification.application.NotificationTexts;
import com.salon.notification.application.StaffTasks;
import com.salon.notification.domain.DeliveryStatus;
import com.salon.notification.domain.Notification;
import com.salon.notification.domain.NotificationDeliveryRepository;
import com.salon.notification.domain.NotificationKind;
import com.salon.notification.domain.NotificationRepository;
import com.salon.notification.domain.StaffTask;
import com.salon.notification.domain.StaffTaskRepository;
import com.salon.notification.domain.StaffTaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.ZONE;
import static com.salon.BookableSalon.at;
import static com.salon.TestApi.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Staff outcome tasks and the desk's daily summary (ADR-0014 decisions 52, 61, 62).
 */
@IntegrationTest
class StaffTaskIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	StaffTasks staffTasks;

	@Autowired
	StaffTaskRepository tasks;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	NotificationDeliveryRepository deliveries;

	@Autowired
	NotificationTexts texts;

	@Autowired
	DeliveryWorker worker;

	@Autowired
	RecordingPushGateway push;

	private BookableSalon salon;

	private UUID cut;

	private TestUser ayseUser;

	private UUID ayse;

	private TestUser desk;

	private TestUser otherBranchDesk;

	private UUID walkIn;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Sonuç Salonu");
		cut = salon.service("Cut", 60);
		ayseUser = api.signUp("Ayşe");
		ayse = salon.member("STAFF", ayseUser, salon.branchId);
		salon.skills(ayse, cut);
		salon.workingHours(ayse, salon.branchId, "10:00", "16:00");
		desk = api.signUp("Desk");
		salon.member("RECEPTIONIST", desk, salon.branchId);
		otherBranchDesk = api.signUp("Other Desk");
		salon.member("RECEPTIONIST", otherBranchDesk, salon.addBranch());
		walkIn = salon.walkIn("Walk-in Client");
	}

	@Test
	void anAppointmentStillConfirmedTwoHoursAfterItsEndBecomesATask() throws Exception {
		String token = "tok-st-" + UUID.randomUUID();
		api.put(ayseUser.accessToken(), "/api/v1/me/devices", """
				{"applicationId": "com.salon.staff", "platform": "ANDROID", "token": "%s"}
				""".formatted(token)).andExpect(status().isOk());
		UUID due = book(ayse, "10:00");
		UUID recent = book(ayse, "12:00");
		endedHoursAgo(due, 3);
		endedHoursAgo(recent, 1);
		awaitListeners();

		staffTasks.createDueTasks();
		staffTasks.createDueTasks();

		StaffTask task = tasks.findByAppointmentId(due).orElseThrow();
		assertThat(task.getStatus()).isEqualTo(StaffTaskStatus.OPEN);
		assertThat(task.getUserId()).isEqualTo(ayseUser.id());
		// Within the two-hour grace period (decision 61).
		assertThat(tasks.findByAppointmentId(recent)).isEmpty();

		List<Notification> outcome = of(ayseUser, NotificationKind.STAFF_OUTCOME_NEEDED);
		assertThat(outcome).hasSize(1);
		assertThat(outcome.getFirst().getId()).isEqualTo(task.getNotificationId());
		assertThat(outcome.getFirst().getAppointmentId()).isEqualTo(due);
		assertThat(texts.render(outcome.getFirst(), NotificationTexts.TURKISH).body()).contains("sonucunu kaydedin");

		// Pushed (outside quiet hours), although the appointment is over: tasks do not lapse.
		jdbc.update("UPDATE notification_delivery SET due_at = now() - interval '1 second' WHERE notification_id = ?",
				task.getNotificationId());
		worker.deliverDue();
		assertThat(deliveries.findByNotificationId(task.getNotificationId()))
			.allMatch(delivery -> delivery.getStatus() == DeliveryStatus.SUBMITTED)
			.hasSize(1);
		assertThat(push.sentTo(token)).extracting(message -> message.data().get("kind"))
			.contains("STAFF_OUTCOME_NEEDED");
	}

	@Test
	void recordingTheOutcomeClosesTheTask() throws Exception {
		UUID completed = book(ayse, "10:00");
		UUID noShow = book(ayse, "12:00");
		endedHoursAgo(completed, 3);
		endedHoursAgo(noShow, 5);
		staffTasks.createDueTasks();

		outcome(completed, "complete");
		outcome(noShow, "no-show");
		awaitListeners();

		StaffTask closed = tasks.findByAppointmentId(completed).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(StaffTaskStatus.CLOSED);
		assertThat(closed.getCloseReason()).isEqualTo("COMPLETED");
		assertThat(closed.getClosedAt()).isNotNull();
		assertThat(tasks.findByAppointmentId(noShow).orElseThrow().getCloseReason()).isEqualTo("NO_SHOW");
	}

	@Test
	void anOutcomeRecordedInTimeNeedsNoTask() throws Exception {
		UUID id = book(ayse, "10:00");
		endedHoursAgo(id, 3);
		outcome(id, "complete");
		awaitListeners();

		staffTasks.createDueTasks();

		assertThat(tasks.findByAppointmentId(id)).isEmpty();
		assertThat(of(ayseUser, NotificationKind.STAFF_OUTCOME_NEEDED)).isEmpty();
	}

	@Test
	void aStaffMemberWithoutAnAccountStillCountsForTheSummary() throws Exception {
		UUID zeynep = salon.staff("Zeynep", "10:00", "16:00", cut);
		UUID id = book(zeynep, "10:00");
		endedHoursAgo(id, 3);

		staffTasks.createDueTasks();

		StaffTask task = tasks.findByAppointmentId(id).orElseThrow();
		assertThat(task.getStatus()).isEqualTo(StaffTaskStatus.OPEN);
		assertThat(task.getUserId()).isNull();
		assertThat(task.getNotificationId()).isNull();
	}

	@Test
	void theBranchDeskGetsADailySummaryOfOutstandingOutcomes() throws Exception {
		UUID first = book(ayse, "10:00");
		UUID second = book(ayse, "12:00");
		endedHoursAgo(first, 3);
		endedHoursAgo(second, 5);
		staffTasks.createDueTasks();
		// Open since before this morning's summary.
		jdbc.update("UPDATE staff_task SET created_at = now() - interval '1 day' WHERE salon_id = ?", salon.salonId);
		LocalDate today = LocalDate.now(ZONE);

		staffTasks.sendDailySummaries(at(today, "08:30"));
		assertThat(of(desk, NotificationKind.DESK_OUTCOMES_SUMMARY)).isEmpty();

		staffTasks.sendDailySummaries(at(today, "09:05"));
		staffTasks.sendDailySummaries(at(today, "15:00"));

		// Desk members of the branch (decision 62): the owner and its receptionist, once a day.
		for (TestUser member : List.of(desk, salon.owner)) {
			List<Notification> summaries = of(member, NotificationKind.DESK_OUTCOMES_SUMMARY);
			assertThat(summaries).hasSize(1);
			assertThat(summaries.getFirst().getItemCount()).isEqualTo(2);
			assertThat(texts.render(summaries.getFirst(), NotificationTexts.TURKISH).body())
				.contains("Kadıköy Şubesi", "2 randevu");
		}
		assertThat(of(otherBranchDesk, NotificationKind.DESK_OUTCOMES_SUMMARY)).isEmpty();
		assertThat(of(ayseUser, NotificationKind.DESK_OUTCOMES_SUMMARY)).isEmpty();

		// The next morning, after one outcome was recorded.
		outcome(first, "complete");
		awaitListeners();
		staffTasks.sendDailySummaries(at(today.plusDays(1), "09:05"));

		assertThat(of(desk, NotificationKind.DESK_OUTCOMES_SUMMARY)).extracting(Notification::getItemCount)
			.containsExactlyInAnyOrder(2, 1);
	}

	@Test
	void tasksAppearingDuringTheDayWaitForTomorrowsSummary() throws Exception {
		UUID id = book(ayse, "10:00");
		endedHoursAgo(id, 3);
		staffTasks.createDueTasks();
		LocalDate today = LocalDate.now(ZONE);
		jdbc.update("UPDATE staff_task SET created_at = ? WHERE appointment_id = ?",
				Timestamp.from(at(today, "14:00")), id);

		staffTasks.sendDailySummaries(at(today, "15:00"));
		assertThat(of(desk, NotificationKind.DESK_OUTCOMES_SUMMARY)).isEmpty();

		staffTasks.sendDailySummaries(at(today.plusDays(1), "09:05"));
		assertThat(of(desk, NotificationKind.DESK_OUTCOMES_SUMMARY)).hasSize(1);
	}

	private UUID book(UUID staffId, String time) throws Exception {
		return UUID.fromString(read(salon.bookAtSalon(salon.owner, walkIn, staffId, at(DAY, time), cut)
			.andExpect(status().isCreated()), "$.id"));
	}

	/** Moves a one-hour appointment into the past (bookings cannot be made there). */
	private void endedHoursAgo(UUID appointmentId, int hours) {
		jdbc.update("""
				UPDATE appointment SET start_at = now() - make_interval(hours => ?) - interval '1 hour',
				    end_at = now() - make_interval(hours => ?), block_end_at = now() - make_interval(hours => ?)
				WHERE id = ?
				""", hours, hours, hours, appointmentId);
	}

	private void outcome(UUID appointmentId, String action) throws Exception {
		api.post(salon.owner.accessToken(), salon.path + "/appointments/" + appointmentId + "/" + action, null)
			.andExpect(status().isOk());
	}

	private List<Notification> of(TestUser user, NotificationKind kind) {
		return notifications.findByUserIdOrderByCreatedAtDesc(user.id())
			.stream()
			.filter(notification -> notification.getKind() == kind)
			.toList();
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
					Long.class) == 0);
	}

}

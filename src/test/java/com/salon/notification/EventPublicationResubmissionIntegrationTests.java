package com.salon.notification;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.notification.application.EventPublicationJobs;
import com.salon.notification.domain.NotificationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Failed listener runs are resubmitted on a schedule (ADR-0014, retries): the listener runs again
 * and, being idempotent, recreates only what is missing.
 */
@IntegrationTest
class EventPublicationResubmissionIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	EventPublicationJobs jobs;

	@Autowired
	NotificationRepository notifications;

	private final List<UUID> touched = new ArrayList<>();

	/** Other tests wait until no publication is incomplete: never leave one behind. */
	@AfterEach
	void completeTouchedPublications() {
		for (UUID publication : touched) {
			jdbc.update("UPDATE event_publication SET status = 'COMPLETED', completion_date = now() "
					+ "WHERE id = ? AND completion_date IS NULL", publication);
		}
	}

	@Test
	void aFailedPublicationIsHandledAgain() throws Exception {
		BookableSalon salon = BookableSalon.create(api, "Yeniden Salonu");
		UUID cut = salon.service("Cut", 60);
		UUID staff = salon.staff("Zeynep", "10:00", "14:00", cut);
		TestUser customer = api.signUpCustomer("Resubmitted Customer");
		salon.booked(customer, staff, at(DAY, "10:00"), cut);
		awaitListeners();
		UUID source = notifications.findByUserIdOrderByCreatedAtDesc(customer.id()).getFirst().getSourceId();
		UUID publication = publicationOf(source);

		// As if the listener had failed before its commit: nothing created, the publication FAILED.
		jdbc.update("DELETE FROM notification_delivery WHERE notification_id IN "
				+ "(SELECT id FROM notification WHERE source_id = ?)", source);
		jdbc.update("DELETE FROM notification WHERE source_id = ?", source);
		markFailed(publication, 1);

		jobs.resubmitFailedPublications();
		awaitListeners();

		assertThat(notifications.findBySourceId(source)).isNotEmpty();
		assertThat(jdbc.queryForObject("SELECT status FROM event_publication WHERE id = ?", String.class, publication))
			.isEqualTo("COMPLETED");
	}

	@Test
	void aPublicationThatKeepsFailingIsLeftForAnOperator() throws Exception {
		BookableSalon salon = BookableSalon.create(api, "Pes Salonu");
		UUID cut = salon.service("Cut", 60);
		UUID staff = salon.staff("Ece", "10:00", "14:00", cut);
		TestUser customer = api.signUpCustomer("Given-up Customer");
		salon.booked(customer, staff, at(DAY, "10:00"), cut);
		awaitListeners();
		UUID source = notifications.findByUserIdOrderByCreatedAtDesc(customer.id()).getFirst().getSourceId();
		UUID publication = publicationOf(source);
		markFailed(publication, 20);

		jobs.resubmitFailedPublications();

		assertThat(jdbc.queryForObject("SELECT status FROM event_publication WHERE id = ?", String.class, publication))
			.isEqualTo("FAILED");
	}

	private UUID publicationOf(UUID historyEntryId) {
		return jdbc.queryForObject("""
				SELECT id FROM event_publication
				WHERE serialized_event LIKE ? AND listener_id LIKE '%AppointmentNotifications%'
				""", UUID.class, "%" + historyEntryId + "%");
	}

	private void markFailed(UUID publication, int attempts) {
		touched.add(publication);
		jdbc.update("""
				UPDATE event_publication SET status = 'FAILED', completion_date = NULL, completion_attempts = ?,
				    publication_date = now() - interval '10 minutes'
				WHERE id = ?
				""", attempts, publication);
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
					Long.class) == 0);
	}

}

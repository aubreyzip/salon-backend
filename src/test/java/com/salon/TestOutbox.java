package com.salon;

import java.time.Duration;

import com.salon.RecordingMessagingConfiguration.RecordingEmailGateway;
import com.salon.RecordingMessagingConfiguration.RecordingSmsGateway;
import com.salon.notification.application.DeliveryWorker;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.awaitility.Awaitility.await;

/**
 * Drives the outbox in tests, where its jobs are disabled: waits for the module listeners, then
 * runs the delivery worker once. The recording email and SMS gateways call {@link #flush()} before
 * every read.
 */
public class TestOutbox {

	private final JdbcTemplate jdbc;

	private final DeliveryWorker worker;

	TestOutbox(JdbcTemplate jdbc, DeliveryWorker worker, RecordingEmailGateway emails, RecordingSmsGateway sms) {
		this.jdbc = jdbc;
		this.worker = worker;
		emails.flushBeforeReading(this::flush);
		sms.flushBeforeReading(this::flush);
	}

	/** Waits until no event publication is incomplete (listeners run asynchronously after commit). */
	public void awaitListeners() {
		await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
					Long.class) == 0);
	}

	/** Delivers everything that is due now. */
	public void flush() {
		awaitListeners();
		worker.deliverDue();
	}

}

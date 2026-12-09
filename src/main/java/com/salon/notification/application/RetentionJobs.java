package com.salon.notification.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Retention (ADR-0014 decision 65, KVKK): deletes in-app notifications after 12 months, the
 * delivery log (every {@code notification_delivery} row, account messages included) after 90 days,
 * and completed event publications after 7 days. Incomplete publications are never deleted: they
 * still need delivery or an operator.
 * <p>
 * Rows are deleted in batches, each in its own short transaction, so a large backlog never holds
 * long locks. Deliveries go first: a notification is deleted only once none of its deliveries is
 * left. Reminders and staff tasks keep their rows; their link to a deleted notification is cleared
 * by the database ({@code ON DELETE SET NULL}). Safe to run on several instances at once.
 * Scheduling is in {@code NotificationScheduler}; tests call {@link #purge()} directly.
 */
@Service
public class RetentionJobs {

	private static final Logger log = LoggerFactory.getLogger(RetentionJobs.class);

	static final int NOTIFICATION_MONTHS = 12;

	static final Duration DELIVERY_LOG = Duration.ofDays(90);

	static final Duration COMPLETED_PUBLICATIONS = Duration.ofDays(7);

	private static final int BATCH_SIZE = 1000;

	private final JdbcClient jdbc;

	private final CompletedEventPublications publications;

	private final TransactionTemplate transactions;

	private final Clock clock;

	RetentionJobs(JdbcClient jdbc, CompletedEventPublications publications,
			PlatformTransactionManager transactionManager, Clock clock) {
		this.jdbc = jdbc;
		this.publications = publications;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	/** What one run deleted. */
	public record Purged(int deliveries, int notifications) {
	}

	public Purged purge() {
		Instant now = clock.instant();
		int deliveries = deleteInBatches("""
				DELETE FROM notification_delivery WHERE id IN (
				    SELECT id FROM notification_delivery WHERE created_at < :cutoff LIMIT :limit)
				""", now.minus(DELIVERY_LOG));
		int notifications = deleteInBatches("""
				DELETE FROM notification WHERE id IN (
				    SELECT n.id FROM notification n
				    WHERE n.created_at < :cutoff
				      AND NOT EXISTS (SELECT 1 FROM notification_delivery d WHERE d.notification_id = n.id)
				    LIMIT :limit)
				""", now.atOffset(ZoneOffset.UTC).minusMonths(NOTIFICATION_MONTHS).toInstant());
		publications.deletePublicationsOlderThan(COMPLETED_PUBLICATIONS);
		if (deliveries > 0 || notifications > 0) {
			log.info("Retention: deleted {} deliveries and {} notifications", deliveries, notifications);
		}
		return new Purged(deliveries, notifications);
	}

	private int deleteInBatches(String sql, Instant cutoff) {
		int total = 0;
		while (true) {
			Integer deleted = transactions.execute(status -> jdbc.sql(sql)
				.param("cutoff", Timestamp.from(cutoff))
				.param("limit", BATCH_SIZE)
				.update());
			total += deleted;
			if (deleted < BATCH_SIZE) {
				return total;
			}
		}
	}

}

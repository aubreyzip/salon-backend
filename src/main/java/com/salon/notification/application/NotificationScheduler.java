package com.salon.notification.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the {@link DeliveryWorker} every 10 seconds, {@link ReminderJobs} every minute, and
 * {@link StaffTasks} (tasks, daily summaries) and {@link EventPublicationJobs} every 5 minutes, and
 * {@link RetentionJobs} daily at 03:30 Istanbul time ({@code salon.notification.jobs.retention-cron}).
 * Disabled with {@code salon.notification.jobs.enabled=false} (tests run them directly).
 * Safe on several instances: claims use {@code FOR UPDATE SKIP LOCKED}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "salon.notification.jobs.enabled", matchIfMissing = true)
class NotificationScheduler {

	private final DeliveryWorker worker;

	private final EventPublicationJobs publications;

	private final ReminderJobs reminders;

	private final StaffTasks tasks;

	private final RetentionJobs retention;

	NotificationScheduler(DeliveryWorker worker, EventPublicationJobs publications, ReminderJobs reminders,
			StaffTasks tasks, RetentionJobs retention) {
		this.worker = worker;
		this.publications = publications;
		this.reminders = reminders;
		this.tasks = tasks;
		this.retention = retention;
	}

	@Scheduled(cron = "${salon.notification.jobs.retention-cron:0 30 3 * * *}", zone = "Europe/Istanbul")
	void purgeExpiredData() {
		retention.purge();
	}

	@Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
	void createOutcomeTasks() {
		tasks.createDueTasks();
	}

	@Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT90S")
	void sendDailySummaries() {
		tasks.sendDailySummaries();
	}

	@Scheduled(fixedDelayString = "${salon.notification.jobs.reminder-interval:PT1M}", initialDelayString = "PT40S")
	void sendReminders() {
		reminders.sendDue();
	}

	@Scheduled(fixedDelayString = "${salon.notification.jobs.delivery-interval:PT10S}", initialDelayString = "PT20S")
	void deliver() {
		worker.deliverDue();
	}

	@Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT2M")
	void resubmitFailedPublications() {
		publications.resubmitFailedPublications();
	}

}

package com.salon.notification.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the {@link DeliveryWorker} every 10 seconds and {@link EventPublicationJobs} every 5
 * minutes. Disabled with {@code salon.notification.jobs.enabled=false} (tests run them directly).
 * Safe on several instances: claims use {@code FOR UPDATE SKIP LOCKED}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "salon.notification.jobs.enabled", matchIfMissing = true)
class NotificationScheduler {

	private final DeliveryWorker worker;

	private final EventPublicationJobs publications;

	NotificationScheduler(DeliveryWorker worker, EventPublicationJobs publications) {
		this.worker = worker;
		this.publications = publications;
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

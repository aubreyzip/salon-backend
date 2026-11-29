package com.salon.notification.application;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.stereotype.Service;

/**
 * Retries failed listener runs (ADR-0014, retries; ADR-0011). A listener that throws leaves its
 * event publication {@code FAILED}; so does one the staleness monitor finds stuck
 * ({@code spring.modulith.events.staleness.*}). This job resubmits them on a schedule
 * ({@code NotificationScheduler}); on restart, outstanding ones are resubmitted as well
 * ({@code republish-outstanding-events-on-restart}). Listeners are idempotent, so a publication
 * that is handled twice changes nothing.
 * <p>
 * The publication registry is shared by every module's listeners; notification hosts the job
 * because its listeners are the only ones today.
 */
@Service
public class EventPublicationJobs {

	private static final Logger log = LoggerFactory.getLogger(EventPublicationJobs.class);

	/** Younger failures wait for the next run, so a crash loop does not retry at full speed. */
	static final Duration MIN_AGE = Duration.ofMinutes(1);

	/** After this many attempts a publication stays {@code FAILED} for an operator to look at. */
	static final int MAX_ATTEMPTS = 20;

	private final FailedEventPublications failed;

	EventPublicationJobs(FailedEventPublications failed) {
		this.failed = failed;
	}

	public void resubmitFailedPublications() {
		failed.resubmit(ResubmissionOptions.defaults()
			.withMinAge(MIN_AGE)
			.withFilter(publication -> {
				boolean retry = publication.getCompletionAttempts() < MAX_ATTEMPTS;
				if (!retry) {
					log.warn("Event publication {} ({}) failed {} times; not resubmitted again",
							publication.getIdentifier(), publication.getEvent().getClass().getSimpleName(),
							publication.getCompletionAttempts());
				}
				return retry;
			}));
	}

}

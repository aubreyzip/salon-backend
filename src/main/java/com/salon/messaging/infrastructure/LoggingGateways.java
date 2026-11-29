package com.salon.messaging.infrastructure;

import com.salon.messaging.EmailGateway;
import com.salon.messaging.PushGateway;
import com.salon.messaging.PushResult;
import com.salon.messaging.SmsGateway;
import com.salon.shared.EmailAddresses;
import com.salon.shared.PhoneNumbers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Placeholder gateways that write messages to the application log instead of delivering them.
 * <p>
 * They exist so that verification flows work before real email and SMS providers are chosen.
 * Messages contain verification codes, so these gateways must never be active in production.
 * Destinations are logged masked only (ADR-0014, KVKK).
 */
@Configuration(proxyBeanMethods = false)
class LoggingGateways {

	private static final Logger log = LoggerFactory.getLogger(LoggingGateways.class);

	@Bean
	@ConditionalOnProperty(name = "salon.messaging.email.provider", havingValue = "log", matchIfMissing = true)
	EmailGateway loggingEmailGateway() {
		log.warn("Email provider is the logging placeholder: emails are written to the log, not delivered. "
				+ "Never use this in production.");
		return message -> log.info("[EMAIL placeholder] to={} subject=\"{}\"\n{}", EmailAddresses.mask(message.to()),
				message.subject(), message.body());
	}

	@Bean
	@ConditionalOnProperty(name = "salon.messaging.sms.provider", havingValue = "log", matchIfMissing = true)
	SmsGateway loggingSmsGateway() {
		log.warn("SMS provider is the logging placeholder: SMS are written to the log, not delivered. "
				+ "Never use this in production.");
		return message -> log.info("[SMS placeholder] to={} text=\"{}\"", PhoneNumbers.mask(message.to()),
				message.text());
	}

	@Bean
	@ConditionalOnProperty(name = "salon.messaging.push.provider", havingValue = "log", matchIfMissing = true)
	PushGateway loggingPushGateway() {
		log.warn("Push provider is the logging placeholder: push notifications are written to the log, not sent. "
				+ "Never use this in production.");
		return message -> {
			log.info("[PUSH placeholder] app={} platform={} token={} title=\"{}\"", message.applicationId(),
					message.platform(), maskToken(message.token()), message.title());
			return new PushResult.Submitted("placeholder-" + message.idempotencyKey());
		};
	}

	/** The first six characters only: enough to tell devices apart in a local log. */
	static String maskToken(String token) {
		return token == null || token.length() <= 6 ? "***" : token.substring(0, 6) + "***";
	}

}

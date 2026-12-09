package com.salon;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.salon.messaging.EmailGateway;
import com.salon.messaging.EmailMessage;
import com.salon.messaging.PushGateway;
import com.salon.messaging.PushMessage;
import com.salon.messaging.PushResult;
import com.salon.messaging.SmsGateway;
import com.salon.messaging.SmsMessage;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the email, SMS and push gateways with in-memory recorders so tests can read what was
 * sent and simulate provider failures.
 * <p>
 * Account messages (codes, invitations) go through the outbox (ADR-0011): the email and SMS
 * recorders flush it ({@link TestOutbox#flush()}) before every read, so tests see what has been
 * delivered by then.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RecordingMessagingConfiguration {

	private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");

	@Bean
	@Primary
	RecordingEmailGateway recordingEmailGateway() {
		return new RecordingEmailGateway();
	}

	@Bean
	@Primary
	RecordingSmsGateway recordingSmsGateway() {
		return new RecordingSmsGateway();
	}

	@Bean
	@Primary
	RecordingPushGateway recordingPushGateway() {
		return new RecordingPushGateway();
	}

	/** The six-digit code in a message text. */
	public static Optional<String> extractCode(String text) {
		Matcher matcher = CODE.matcher(text);
		return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
	}

	public static class RecordingEmailGateway implements EmailGateway {

		private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();

		private final List<EmailMessage> failed = new CopyOnWriteArrayList<>();

		private final Set<String> failingRecipients = ConcurrentHashMap.newKeySet();

		private volatile Runnable beforeRead = () -> {
		};

		@Override
		public void send(EmailMessage message) {
			if (failingRecipients.contains(message.to())) {
				failed.add(message);
				throw new IllegalStateException("Simulated email provider failure for " + message.to());
			}
			sent.add(message);
		}

		void flushBeforeReading(Runnable flush) {
			this.beforeRead = flush;
		}

		/** Messages the provider was asked to send but failed on ({@link #failDeliveryTo}). */
		public List<EmailMessage> failedTo(String to) {
			beforeRead.run();
			return failed.stream().filter(message -> message.to().equals(to)).toList();
		}

		/** Makes sends to this (normalized) address fail until {@link #restoreDeliveryTo} is called. */
		public void failDeliveryTo(String to) {
			failingRecipients.add(to);
		}

		public void restoreDeliveryTo(String to) {
			failingRecipients.remove(to);
		}

		public List<EmailMessage> sentTo(String to) {
			beforeRead.run();
			return sent.stream().filter(message -> message.to().equals(to)).toList();
		}

		public String lastCodeSentTo(String to) {
			List<EmailMessage> messages = sentTo(to);
			if (messages.isEmpty()) {
				throw new AssertionError("No email sent to " + to);
			}
			String body = messages.getLast().body();
			return extractCode(body).orElseThrow(() -> new AssertionError("No code in email: " + body));
		}

	}

	public static class RecordingSmsGateway implements SmsGateway {

		private final List<SmsMessage> sent = new CopyOnWriteArrayList<>();

		private final List<SmsMessage> failed = new CopyOnWriteArrayList<>();

		private final Set<String> failingRecipients = ConcurrentHashMap.newKeySet();

		private volatile Runnable beforeRead = () -> {
		};

		void flushBeforeReading(Runnable flush) {
			this.beforeRead = flush;
		}

		@Override
		public void send(SmsMessage message) {
			if (failingRecipients.contains(message.to())) {
				failed.add(message);
				throw new IllegalStateException("Simulated SMS provider failure");
			}
			sent.add(message);
		}

		/** Makes sends to this number fail until {@link #restoreDeliveryTo} is called. */
		public void failDeliveryTo(String to) {
			failingRecipients.add(to);
		}

		public void restoreDeliveryTo(String to) {
			failingRecipients.remove(to);
		}

		/** Messages the provider was asked to send but failed on ({@link #failDeliveryTo}). */
		public List<SmsMessage> failedTo(String to) {
			beforeRead.run();
			return failed.stream().filter(message -> message.to().equals(to)).toList();
		}

		public List<SmsMessage> sentTo(String to) {
			beforeRead.run();
			return sent.stream().filter(message -> message.to().equals(to)).toList();
		}

		public String lastCodeSentTo(String to) {
			List<SmsMessage> messages = sentTo(to);
			if (messages.isEmpty()) {
				throw new AssertionError("No SMS sent to " + to);
			}
			String text = messages.getLast().text();
			return extractCode(text).orElseThrow(() -> new AssertionError("No code in SMS: " + text));
		}

	}

	/**
	 * Records pushes per token. Tokens can be made to fail (a provider outage) or to be reported as
	 * invalid.
	 */
	public static class RecordingPushGateway implements PushGateway {

		private final List<PushMessage> sent = new CopyOnWriteArrayList<>();

		private final Set<String> failingTokens = ConcurrentHashMap.newKeySet();

		private final Set<String> invalidTokens = ConcurrentHashMap.newKeySet();

		private final Map<String, Runnable> duringNextSend = new ConcurrentHashMap<>();

		@Override
		public PushResult send(PushMessage message) {
			Runnable during = duringNextSend.remove(message.token());
			if (during != null) {
				during.run();
			}
			if (failingTokens.contains(message.token())) {
				throw new IllegalStateException("Simulated push provider failure");
			}
			if (invalidTokens.contains(message.token())) {
				return new PushResult.InvalidToken();
			}
			sent.add(message);
			return new PushResult.Submitted("test-" + message.idempotencyKey());
		}

		/** Makes sends to this token fail until {@link #restoreDeliveryTo} is called. */
		public void failDeliveryTo(String token) {
			failingTokens.add(token);
		}

		public void restoreDeliveryTo(String token) {
			failingTokens.remove(token);
		}

		/** The provider reports this token as unregistered from now on. */
		public void reportInvalid(String token) {
			invalidTokens.add(token);
		}

		/** Runs the action inside the next send to this token, e.g. to let another worker interfere. */
		public void duringNextSendTo(String token, Runnable action) {
			duringNextSend.put(token, action);
		}

		public List<PushMessage> sentTo(String token) {
			return sent.stream().filter(message -> message.token().equals(token)).toList();
		}

	}

}

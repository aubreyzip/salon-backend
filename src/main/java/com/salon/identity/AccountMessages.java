package com.salon.identity;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.salon.identity.application.IdentityProperties;
import com.salon.identity.domain.ChallengePurpose;
import com.salon.identity.domain.UserAccountRepository;
import com.salon.identity.domain.VerificationChallenge;
import com.salon.identity.domain.VerificationChallengeRepository;
import com.salon.messaging.EmailMessage;
import com.salon.messaging.OutgoingMessage;
import com.salon.messaging.SmsMessage;
import com.salon.shared.SecureTokens;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds account messages when they are sent (ADR-0011), for the delivery worker. A code is minted
 * here: its hash is stored in the caller's transaction, which must commit before the message goes
 * to the provider, and the code itself exists only in the returned message. Each call mints a new
 * code, so a retried send replaces the code of a failed one.
 * <p>
 * Texts are Turkish ({@code identity/messages_tr.properties}).
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AccountMessages {

	private static final Locale TURKISH = Locale.forLanguageTag("tr");

	private static final int CODE_DIGITS = 6;

	private final VerificationChallengeRepository challenges;

	private final UserAccountRepository users;

	private final IdentityProperties properties;

	private final MessageSource texts;

	private final Clock clock;

	AccountMessages(VerificationChallengeRepository challenges, UserAccountRepository users,
			IdentityProperties properties, Clock clock) {
		this.challenges = challenges;
		this.users = users;
		this.properties = properties;
		this.clock = clock;
		ResourceBundleMessageSource source = new ResourceBundleMessageSource();
		source.setBasename("identity/messages");
		source.setDefaultEncoding(StandardCharsets.UTF_8.name());
		source.setFallbackToSystemLocale(false);
		source.setDefaultLocale(TURKISH);
		this.texts = source;
	}

	/**
	 * @param sourceId as in {@link AccountMessageRequested}
	 * @return the message to send now, or empty if it no longer applies: the code was replaced by a
	 * newer request, used, or has expired, or the account is gone
	 */
	public Optional<OutgoingMessage> prepare(AccountMessageRequested.Kind kind, UUID sourceId) {
		if (kind == AccountMessageRequested.Kind.DUPLICATE_REGISTRATION) {
			return users.findById(sourceId).map(user -> email(user.getEmail(), kind.name()));
		}
		Instant now = clock.instant();
		return challenges.findById(sourceId)
			.filter(challenge -> challenge.isDeliverable(now, properties.maxCodeAttempts()))
			.map(challenge -> {
				String code = SecureTokens.newNumericCode(CODE_DIGITS);
				challenge.mintCode(code);
				return codeMessage(challenge, code, Duration.between(now, challenge.getExpiresAt()));
			});
	}

	private OutgoingMessage codeMessage(VerificationChallenge challenge, String code, Duration validFor) {
		String key = challenge.getPurpose().name();
		if (challenge.getPurpose() == ChallengePurpose.PHONE_VERIFICATION) {
			return new SmsMessage(challenge.getTarget(), text(key + ".text", code));
		}
		// Whole minutes left, rounded up: 15 for a code sent right after it was requested.
		long minutes = Math.ceilDiv(validFor.toSeconds(), 60);
		return email(challenge.getTarget(), key, code, minutes);
	}

	private EmailMessage email(String to, String key, Object... args) {
		return new EmailMessage(to, text(key + ".subject", args), text(key + ".body", args));
	}

	private String text(String key, Object... args) {
		return texts.getMessage(key, args, TURKISH);
	}

}

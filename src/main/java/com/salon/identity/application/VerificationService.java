package com.salon.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.salon.identity.AccountMessageRequested;
import com.salon.identity.domain.ChallengeChannel;
import com.salon.identity.domain.ChallengePurpose;
import com.salon.identity.domain.UserAccount;
import com.salon.identity.domain.VerificationChallenge;
import com.salon.identity.domain.VerificationChallengeRepository;
import com.salon.shared.ApiException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues and checks one-time codes, with resend intervals and hourly limits per user and per
 * phone number (protection against SMS pumping).
 * <p>
 * Issuing creates the challenge and publishes {@link AccountMessageRequested} in the caller's
 * transaction (the outbox, ADR-0011). The code itself is minted when the message is sent
 * ({@code identity.AccountMessages}), so a rolled-back request sends nothing.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ApiException.class)
class VerificationService {

	private static final Duration RATE_WINDOW = Duration.ofHours(1);

	private final VerificationChallengeRepository challenges;

	private final ApplicationEventPublisher events;

	private final IdentityProperties properties;

	private final Clock clock;

	VerificationService(VerificationChallengeRepository challenges, ApplicationEventPublisher events,
			IdentityProperties properties, Clock clock) {
		this.challenges = challenges;
		this.events = events;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Creates a new challenge, invalidates earlier unused ones for the same purpose and requests its
	 * message. A replaced challenge whose message has not gone out yet is never sent.
	 * @throws ApiException with {@code VERIFICATION_RATE_LIMITED} when limits are exceeded
	 */
	void issue(UserAccount user, ChallengePurpose purpose, ChallengeChannel channel, String target) {
		Instant now = clock.instant();
		enforceRateLimits(user.getId(), purpose, channel, target, now);

		challenges.findByUserIdAndPurposeAndConsumedAtIsNull(user.getId(), purpose)
			.forEach(previous -> previous.invalidate(now));

		Duration ttl = channel == ChallengeChannel.SMS ? properties.smsCodeTtl() : properties.emailCodeTtl();
		VerificationChallenge challenge = challenges
			.save(new VerificationChallenge(user.getId(), purpose, channel, target, now, now.plus(ttl)));
		events.publishEvent(new AccountMessageRequested(messageKind(purpose, channel), challenge.getId(), user.getId()));
	}

	/**
	 * Checks a code against the latest challenge. Failed attempts are counted, so callers must not
	 * roll back their transaction when verification fails.
	 */
	Optional<VerificationChallenge> verify(UUID userId, ChallengePurpose purpose, String code) {
		Instant now = clock.instant();
		VerificationChallenge challenge = challenges.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(userId, purpose)
			.orElse(null);
		if (challenge == null || !challenge.isUsable(now, properties.maxCodeAttempts())) {
			return Optional.empty();
		}
		return challenge.attempt(code, now) ? Optional.of(challenge) : Optional.empty();
	}

	private void enforceRateLimits(UUID userId, ChallengePurpose purpose, ChallengeChannel channel, String target,
			Instant now) {
		boolean resentTooSoon = challenges.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(userId, purpose)
			.map(latest -> latest.getCreatedAt().plus(properties.codeResendInterval()).isAfter(now))
			.orElse(false);
		Instant windowStart = now.minus(RATE_WINDOW);
		boolean tooManyForUser = challenges.countByUserIdAndPurposeAndCreatedAtAfter(userId, purpose,
				windowStart) >= properties.maxCodesPerHour();
		boolean tooManyForTarget = channel == ChallengeChannel.SMS
				&& challenges.countByTargetAndCreatedAtAfter(target, windowStart) >= properties.maxCodesPerHour();
		if (resentTooSoon || tooManyForUser || tooManyForTarget) {
			throw IdentityErrors.verificationRateLimited();
		}
	}

	private static AccountMessageRequested.Kind messageKind(ChallengePurpose purpose, ChallengeChannel channel) {
		AccountMessageRequested.Kind kind = switch (purpose) {
			case EMAIL_VERIFICATION -> AccountMessageRequested.Kind.EMAIL_VERIFICATION;
			case PASSWORD_RESET -> AccountMessageRequested.Kind.PASSWORD_RESET;
			case PHONE_VERIFICATION -> AccountMessageRequested.Kind.PHONE_VERIFICATION;
			case LOGIN_OTP -> throw new IllegalArgumentException("Login codes are not issued");
		};
		if (kind.bySms() != (channel == ChallengeChannel.SMS)) {
			throw new IllegalArgumentException(purpose + " is not sent by " + channel);
		}
		return kind;
	}

}

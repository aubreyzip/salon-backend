package com.salon.identity.domain;

import java.time.Instant;
import java.util.UUID;

import com.salon.shared.BaseEntity;
import com.salon.shared.SecureTokens;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.Table;

/**
 * A one-time code sent to an email address or phone number. Only a hash of the code is stored.
 * <p>
 * The code is minted when the message is sent ({@link #mintCode}, ADR-0011), not when it is
 * requested: until then the challenge has no code and cannot be used. A failed send is retried
 * with a new code, which replaces the earlier one.
 */
@Entity
@Table(name = "verification_challenge")
public class VerificationChallenge extends BaseEntity {

	private UUID userId;

	@Enumerated(EnumType.STRING)
	private ChallengePurpose purpose;

	@Enumerated(EnumType.STRING)
	private ChallengeChannel channel;

	private String target;

	private String codeHash;

	private int attempts;

	private Instant expiresAt;

	private Instant consumedAt;

	private Instant createdAt;

	protected VerificationChallenge() {
	}

	public VerificationChallenge(UUID userId, ChallengePurpose purpose, ChallengeChannel channel, String target,
			Instant now, Instant expiresAt) {
		this.userId = userId;
		this.purpose = purpose;
		this.channel = channel;
		this.target = target;
		this.createdAt = now;
		this.expiresAt = expiresAt;
	}

	/** Whether a code may still be sent: not consumed or replaced, not expired, attempts left. */
	public boolean isDeliverable(Instant now, int maxAttempts) {
		return consumedAt == null && expiresAt.isAfter(now) && attempts < maxAttempts;
	}

	/** Whether a code can be checked: deliverable, and a code has been sent. */
	public boolean isUsable(Instant now, int maxAttempts) {
		return codeHash != null && isDeliverable(now, maxAttempts);
	}

	/** Stores the hash of a newly minted code, replacing any earlier one (a retried send). */
	public void mintCode(String code) {
		this.codeHash = SecureTokens.hashOtp(getId(), code);
	}

	/**
	 * Checks the code and counts the attempt. A matching code consumes the challenge.
	 */
	public boolean attempt(String code, Instant now) {
		attempts++;
		boolean matches = codeHash != null
				&& SecureTokens.constantTimeEquals(codeHash, SecureTokens.hashOtp(getId(), code));
		if (matches) {
			consumedAt = now;
		}
		return matches;
	}

	public void invalidate(Instant now) {
		if (consumedAt == null) {
			consumedAt = now;
		}
	}

	public ChallengePurpose getPurpose() {
		return purpose;
	}

	public ChallengeChannel getChannel() {
		return channel;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public UUID getUserId() {
		return userId;
	}

	public String getTarget() {
		return target;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}

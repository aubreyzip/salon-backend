package com.salon.salons;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.salon.messaging.EmailMessage;
import com.salon.salons.domain.SalonRepository;
import com.salon.salons.domain.StaffInvitationRepository;
import com.salon.salons.domain.StaffMemberRepository;
import com.salon.shared.SecureTokens;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds invitation emails when they are sent (ADR-0011), for the delivery worker. The token is
 * minted here: its hash is stored in the caller's transaction, which must commit before the email
 * goes to the provider, and the token itself exists only in the returned message. Each call mints
 * a new token, so a retried send replaces the token of a failed one.
 * <p>
 * The text is Turkish ({@code salons/messages_tr.properties}).
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class InvitationMessages {

	private static final Locale TURKISH = Locale.forLanguageTag("tr");

	private final StaffInvitationRepository invitations;

	private final SalonRepository salons;

	private final StaffMemberRepository staff;

	private final MessageSource texts;

	private final Clock clock;

	InvitationMessages(StaffInvitationRepository invitations, SalonRepository salons, StaffMemberRepository staff,
			Clock clock) {
		this.invitations = invitations;
		this.salons = salons;
		this.staff = staff;
		this.clock = clock;
		ResourceBundleMessageSource source = new ResourceBundleMessageSource();
		source.setBasename("salons/messages");
		source.setDefaultEncoding(StandardCharsets.UTF_8.name());
		source.setFallbackToSystemLocale(false);
		source.setDefaultLocale(TURKISH);
		this.texts = source;
	}

	/**
	 * @return the email to send now, or empty if the invitation is no longer open (accepted,
	 * cancelled, replaced by a newer one, or expired)
	 */
	public Optional<EmailMessage> prepare(UUID invitationId) {
		Instant now = clock.instant();
		return invitations.findById(invitationId).filter(invitation -> invitation.isOpen(now)).map(invitation -> {
			String salonName = salons.findById(invitation.getSalonId()).orElseThrow().getName();
			String staffName = staff.findByIdAndSalonId(invitation.getStaffId(), invitation.getSalonId())
				.orElseThrow()
				.getDisplayName();
			String token = SecureTokens.newUrlSafeToken();
			invitation.mintToken(SecureTokens.sha256(token));
			// Whole days left, rounded up: 7 for an email sent right after the invitation.
			long days = Math.ceilDiv(Duration.between(now, invitation.getExpiresAt()).toSeconds(),
					Duration.ofDays(1).toSeconds());
			Object[] args = { salonName, staffName, token, days };
			return new EmailMessage(invitation.getEmail(),
					texts.getMessage("STAFF_INVITATION.subject", args, TURKISH),
					texts.getMessage("STAFF_INVITATION.body", args, TURKISH));
		});
	}

}

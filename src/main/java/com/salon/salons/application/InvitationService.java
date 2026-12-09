package com.salon.salons.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.salon.audit.AuditLog;
import com.salon.audit.AuditRecord;
import com.salon.identity.UserDirectory;
import com.salon.identity.UserSummary;
import com.salon.salons.StaffInvitationIssued;
import com.salon.salons.domain.Salon;
import com.salon.salons.domain.SalonErrors;
import com.salon.salons.domain.SalonRepository;
import com.salon.salons.domain.StaffInvitation;
import com.salon.salons.domain.StaffInvitationRepository;
import com.salon.salons.domain.StaffMember;
import com.salon.salons.domain.StaffMemberRepository;
import com.salon.shared.EmailAddresses;
import com.salon.shared.SecureTokens;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invitations that link a user account to a staff member. The invitation is bound to an email
 * address: only the account with that (verified) email can accept it.
 */
@Service
@Transactional
public class InvitationService {

	static final Duration INVITATION_TTL = Duration.ofDays(7);

	private final StaffInvitationRepository invitations;

	private final StaffMemberRepository staff;

	private final SalonRepository salons;

	private final UserDirectory userDirectory;

	private final ApplicationEventPublisher events;

	private final AuditLog auditLog;

	private final Clock clock;

	InvitationService(StaffInvitationRepository invitations, StaffMemberRepository staff, SalonRepository salons,
			UserDirectory userDirectory, ApplicationEventPublisher events, AuditLog auditLog, Clock clock) {
		this.invitations = invitations;
		this.staff = staff;
		this.salons = salons;
		this.userDirectory = userDirectory;
		this.events = events;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * Replaces any open invitation for the staff member and requests the email for a new one. The
	 * token is minted when the email is sent ({@code salons.InvitationMessages}, ADR-0011), so the
	 * replaced invitation stops working now and a rolled-back request sends nothing.
	 */
	void invite(Salon salon, StaffMember member, String email, UUID invitedByUserId, Instant now) {
		invitations.findBySalonIdAndStaffIdAndAcceptedAtIsNullAndRevokedAtIsNull(salon.getId(), member.getId())
			.forEach(previous -> previous.revoke(now));

		StaffInvitation invitation = invitations.save(new StaffInvitation(salon.getId(), member.getId(),
				EmailAddresses.normalize(email), invitedByUserId, now, now.plus(INVITATION_TTL)));
		events.publishEvent(new StaffInvitationIssued(invitation.getId(), salon.getId()));
		auditLog.record(new AuditRecord(invitedByUserId, salon.getId(), "salons.staff.invited", "staff_member",
				member.getId().toString(), null));
	}

	public MySalonView accept(UUID userId, String token) {
		Instant now = clock.instant();
		StaffInvitation invitation = invitations.findByTokenHash(SecureTokens.sha256(token))
			.filter(candidate -> candidate.isOpen(now))
			.orElseThrow(SalonErrors::invitationInvalid);
		UserSummary user = userDirectory.find(userId)
			.filter(candidate -> candidate.active() && candidate.emailVerified())
			.orElseThrow(SalonErrors::invitationInvalid);
		if (!user.email().equals(invitation.getEmail())) {
			throw SalonErrors.invitationEmailMismatch();
		}

		UUID salonId = invitation.getSalonId();
		// Same lock as staff changes: membership changes in one salon run one at a time.
		Salon salon = salons.findByIdForUpdate(salonId).orElseThrow(SalonErrors::invitationInvalid);
		salon.ensureModifiable();
		StaffMember member = staff.findByIdAndSalonId(invitation.getStaffId(), salonId)
			.filter(StaffMember::isActive)
			.orElseThrow(SalonErrors::invitationInvalid);
		// One membership row per user and salon: former members are reactivated, not re-linked.
		staff.findBySalonIdAndUserId(salonId, userId).ifPresent(existing -> {
			throw existing.isActive() ? SalonErrors.alreadyAMember() : SalonErrors.formerMember();
		});
		member.linkUser(userId, now);
		invitation.accept(userId, now);
		auditLog.record(new AuditRecord(userId, salonId, "salons.invitation.accepted", "staff_member",
				member.getId().toString(), null));

		return new MySalonView(salonId, salon.getName(), salon.getSlug(), salon.getStatus(), member.getId(),
				member.getRole(), member.getRole().permissions());
	}

}

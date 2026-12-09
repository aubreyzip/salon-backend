package com.salon.salons;

import java.util.UUID;

/**
 * A staff invitation was issued and its email is to be sent (ADR-0011). Published in the
 * inviting transaction and stored in the outbox, so it carries ids only. The token does not exist
 * yet: it is minted when the email is sent ({@link InvitationMessages}).
 */
public record StaffInvitationIssued(UUID invitationId, UUID salonId) {
}

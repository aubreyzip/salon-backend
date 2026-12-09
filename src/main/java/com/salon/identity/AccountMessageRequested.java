package com.salon.identity;

import java.util.UUID;

/**
 * An account message is to be sent (ADR-0011): a verification, password reset or phone code, or
 * the notice that someone tried to register with an address that already has an account. Published
 * in the requesting transaction and stored in the outbox, so it carries ids only. A code does not
 * exist yet: it is minted when the message is sent ({@link AccountMessages}).
 *
 * @param sourceId the verification challenge, or the user for {@link Kind#DUPLICATE_REGISTRATION}
 */
public record AccountMessageRequested(Kind kind, UUID sourceId, UUID userId) {

	public enum Kind {

		EMAIL_VERIFICATION, PASSWORD_RESET, PHONE_VERIFICATION, DUPLICATE_REGISTRATION;

		public boolean bySms() {
			return this == PHONE_VERIFICATION;
		}

	}

}

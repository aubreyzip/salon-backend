package com.salon.shared;

import java.util.Locale;

public final class EmailAddresses {

	private EmailAddresses() {
	}

	/**
	 * Trims and lower-cases an email address. Uses {@link Locale#ROOT}: under a Turkish default
	 * locale {@code "I".toLowerCase()} yields a dotless {@code "ı"}, which would break lookups.
	 */
	public static String normalize(String email) {
		return email.strip().toLowerCase(Locale.ROOT);
	}

	/** Masks an address for logs, e.g. {@code a***@example.com}. */
	public static String mask(String email) {
		if (email == null) {
			return "***";
		}
		int at = email.indexOf('@');
		return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
	}

}

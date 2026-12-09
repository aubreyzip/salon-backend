package com.salon.messaging;

/**
 * A message ready for a provider: an {@link EmailMessage} or an {@link SmsMessage}. Holds the
 * destination and possibly a secret (a code or an invitation token): keep it in memory only.
 */
public sealed interface OutgoingMessage permits EmailMessage, SmsMessage {

}

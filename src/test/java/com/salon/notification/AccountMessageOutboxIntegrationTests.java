package com.salon.notification;

import java.util.Map;
import java.util.UUID;

import com.salon.IntegrationTest;
import com.salon.RecordingMessagingConfiguration;
import com.salon.RecordingMessagingConfiguration.RecordingEmailGateway;
import com.salon.RecordingMessagingConfiguration.RecordingSmsGateway;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import com.salon.TestOutbox;
import com.salon.identity.AccountMessageRequested;
import com.salon.identity.application.ProfileService;
import com.salon.messaging.EmailMessage;
import com.salon.messaging.SmsMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import static com.salon.TestApi.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Account messages through the outbox (ADR-0011, ADR-0014 slice 9): verification codes, password
 * reset codes, phone codes and staff invitations are sent after commit by the delivery worker, and
 * their secrets are minted when they are sent.
 */
@IntegrationTest
@RecordApplicationEvents
class AccountMessageOutboxIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	TestOutbox outbox;

	@Autowired
	RecordingEmailGateway emails;

	@Autowired
	RecordingSmsGateway sms;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	ApplicationEventPublisher publisher;

	@Autowired
	ProfileService profiles;

	@Autowired
	ApplicationEvents events;

	@Test
	void aCodeIsMintedWhenItIsSentAndStoredOnlyAsAHash() throws Exception {
		String email = TestApi.uniqueEmail();
		register(email);
		outbox.awaitListeners();

		// Committed, but not sent yet: no code exists until delivery.
		assertThat(challengeHash(email)).isNull();
		Map<String, Object> pending = deliveryOf(email);
		assertThat(pending).containsEntry("status", "PENDING")
			.containsEntry("channel", "EMAIL")
			.containsEntry("message_kind", "EMAIL_VERIFICATION");
		assertThat(pending.get("notification_id")).isNull();

		String code = emails.lastCodeSentTo(email);

		assertThat(deliveryOf(email)).containsEntry("status", "SUBMITTED")
			.containsEntry("destination_masked", "u***@example.com");
		assertThat(challengeHash(email)).isNotNull().isNotEqualTo(code);
		EmailMessage sent = emails.sentTo(email).getLast();
		assertThat(sent.subject()).isEqualTo("Salon hesabınızı doğrulayın");
		assertThat(sent.body()).isEqualTo("Doğrulama kodunuz: " + code + ". Kod 15 dakika geçerlidir.");
		api.post(null, "/api/v1/auth/email/verify", """
				{"email": "%s", "code": "%s"}
				""".formatted(email, code)).andExpect(status().isNoContent());
	}

	@Test
	void aRolledBackRequestSendsNothing() throws Exception {
		TestUser user = api.signUp("Rolled Back");
		String phone = TestApi.uniqueMobile();

		transactions.executeWithoutResult(status -> {
			profiles.requestPhoneVerification(user.id(), phone);
			status.setRollbackOnly();
		});
		outbox.flush();

		assertThat(sms.sentTo(phone)).isEmpty();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM verification_challenge WHERE target = ?", Long.class,
				phone))
			.isZero();
	}

	@Test
	void aFailedSendIsRetriedWithANewCodeAndTheFailedOneNeverWorks() throws Exception {
		TestUser user = api.signUp("Retried");
		String phone = TestApi.uniqueMobile();
		sms.failDeliveryTo(phone);
		try {
			// The provider is down: the request still succeeds (ADR-0011).
			requestPhoneCode(user, phone).andExpect(status().isAccepted());
			assertThat(sms.sentTo(phone)).isEmpty();
			assertThat(deliveryOf(user.id(), "PHONE_VERIFICATION")).containsEntry("status", "PENDING")
				.containsEntry("attempts", 1)
				.containsEntry("last_error", "PROVIDER_ERROR");
		}
		finally {
			sms.restoreDeliveryTo(phone);
		}
		String failedCode = RecordingMessagingConfiguration.extractCode(sms.failedTo(phone).getLast().text())
			.orElseThrow();

		jdbc.update("UPDATE notification_delivery SET due_at = now() - interval '1 second' "
				+ "WHERE user_id = ? AND message_kind = 'PHONE_VERIFICATION'", user.id());
		String code = sms.lastCodeSentTo(phone);

		assertThat(sms.sentTo(phone)).extracting(SmsMessage::text)
			.containsExactly("Salon doğrulama kodunuz: " + code + ". Bu kodu kimseyle paylaşmayın.");
		assertThat(deliveryOf(user.id(), "PHONE_VERIFICATION")).containsEntry("status", "SUBMITTED")
			.containsEntry("attempts", 2);
		if (!code.equals(failedCode)) {
			confirmPhone(user, failedCode).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_CODE"));
		}
		confirmPhone(user, code).andExpect(status().isNoContent());
	}

	@Test
	void aCodeSupersededBeforeDeliveryIsNotSent() throws Exception {
		TestUser user = api.signUp("Superseded");
		String phone = TestApi.uniqueMobile();

		requestPhoneCode(user, phone).andExpect(status().isAccepted());
		requestPhoneCode(user, phone).andExpect(status().isAccepted());

		assertThat(sms.sentTo(phone)).hasSize(1);
		assertThat(jdbc.queryForList("""
				SELECT status, last_error FROM notification_delivery
				WHERE user_id = ? AND message_kind = 'PHONE_VERIFICATION' ORDER BY created_at
				""", user.id()))
			.extracting(row -> row.get("status") + " " + row.get("last_error"))
			.containsExactly("SKIPPED NO_LONGER_VALID", "SUBMITTED null");
		confirmPhone(user, sms.lastCodeSentTo(phone)).andExpect(status().isNoContent());
	}

	@Test
	void aRedeliveredEventSendsOneMessage() throws Exception {
		String email = TestApi.uniqueEmail();
		register(email);
		outbox.awaitListeners();
		AccountMessageRequested requested = events.stream(AccountMessageRequested.class).reduce((a, b) -> b)
			.orElseThrow();

		transactions.executeWithoutResult(status -> publisher.publishEvent(requested));

		assertThat(emails.sentTo(email)).hasSize(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_delivery WHERE source_id = ?", Long.class,
				requested.sourceId()))
			.isEqualTo(1);
	}

	@Test
	void anInvitationCancelledBeforeDeliveryIsNotSent() throws Exception {
		TestUser owner = api.signUp("Owner");
		UUID salonId = api.createSalon(owner, "Cancelled Invitation");
		String invitee = TestApi.uniqueEmail();
		String staffId = read(api.post(owner.accessToken(), "/api/v1/salons/" + salonId + "/staff", """
				{"displayName": "Invitee", "role": "STAFF", "bookable": true, "inviteEmail": "%s"}
				""".formatted(invitee)).andExpect(status().isCreated()), "$.id");

		api.delete(owner.accessToken(), "/api/v1/salons/" + salonId + "/staff/" + staffId + "/invitations")
			.andExpect(status().isNoContent());

		assertThat(emails.sentTo(invitee)).isEmpty();
		assertThat(jdbc.queryForMap("""
				SELECT d.status, d.last_error, d.user_id FROM notification_delivery d
				JOIN staff_invitation i ON i.id = d.source_id
				WHERE i.salon_id = ?
				""", salonId))
			.containsEntry("status", "SKIPPED")
			.containsEntry("last_error", "NO_LONGER_VALID")
			.containsEntry("user_id", null);
		assertThat(jdbc.queryForObject("SELECT token_hash FROM staff_invitation WHERE salon_id = ?", String.class,
				salonId))
			.as("no token was ever minted")
			.isNull();
	}

	@Test
	void anInvitationIsDeliveredAfterAProviderOutage() throws Exception {
		TestUser owner = api.signUp("Owner");
		TestUser invitee = api.signUp("Invitee");
		UUID salonId = api.createSalon(owner, "Outage Salon");
		emails.failDeliveryTo(invitee.email());
		try {
			api.post(owner.accessToken(), "/api/v1/salons/" + salonId + "/staff", """
					{"displayName": "Invitee", "role": "STAFF", "bookable": true, "inviteEmail": "%s"}
					""".formatted(invitee.email())).andExpect(status().isCreated());
			assertThat(emails.failedTo(invitee.email())).hasSize(1);
		}
		finally {
			emails.restoreDeliveryTo(invitee.email());
		}
		jdbc.update("""
				UPDATE notification_delivery SET due_at = now() - interval '1 second'
				WHERE source_id IN (SELECT id FROM staff_invitation WHERE salon_id = ?)
				""", salonId);

		String token = api.lastInvitationTokenSentTo(invitee.email());
		EmailMessage failed = emails.failedTo(invitee.email()).getLast();

		assertThat(failed.body()).doesNotContain(token);
		EmailMessage invitation = emails.sentTo(invitee.email()).getLast();
		assertThat(invitation.subject()).isEqualTo("Outage Salon sizi ekibine davet ediyor");
		assertThat(invitation.body()).isEqualTo("Outage Salon sizi Salon'da Invitee olarak ekibine davet etti. "
				+ "Salon uygulamasına bu e-posta adresiyle giriş yapın ve şu davet kodunu girin: " + token
				+ "\nDavet 7 gün geçerlidir.");
		api.post(invitee.accessToken(), "/api/v1/me/invitations/accept", "{\"token\": \"%s\"}".formatted(token))
			.andExpect(status().isOk());
	}

	private void register(String email) throws Exception {
		api.perform(HttpMethod.POST, null, "/api/v1/auth/register", """
				{"email": "%s", "password": "%s", "displayName": "Outbox"}
				""".formatted(email, TestApi.PASSWORD)).andExpect(status().isAccepted());
	}

	private ResultActions requestPhoneCode(TestUser user, String phone)
			throws Exception {
		return api.post(user.accessToken(), "/api/v1/me/phone", "{\"phone\": \"" + phone + "\"}");
	}

	private ResultActions confirmPhone(TestUser user, String code)
			throws Exception {
		return api.post(user.accessToken(), "/api/v1/me/phone/verify", "{\"code\": \"" + code + "\"}");
	}

	private String challengeHash(String email) {
		return jdbc.queryForObject("""
				SELECT c.code_hash FROM verification_challenge c JOIN user_account u ON u.id = c.user_id
				WHERE u.email = ? ORDER BY c.created_at DESC LIMIT 1
				""", String.class, email);
	}

	private Map<String, Object> deliveryOf(String email) {
		return jdbc.queryForMap("""
				SELECT d.* FROM notification_delivery d JOIN user_account u ON u.id = d.user_id
				WHERE u.email = ? AND d.message_kind IS NOT NULL
				""", email);
	}

	private Map<String, Object> deliveryOf(UUID userId, String kind) {
		return jdbc.queryForMap("SELECT * FROM notification_delivery WHERE user_id = ? AND message_kind = ?", userId,
				kind);
	}

}

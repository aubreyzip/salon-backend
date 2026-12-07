package com.salon.booking;

import java.util.UUID;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.at;
import static com.salon.TestApi.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Editing walk-in client records with {@code CLIENT_MANAGE} (ADR-0014 decisions 54, 63): owners,
 * managers and receptionists; receptionists only for clients with an appointment in their
 * branches; account-linked records are not editable; audited without names or phones.
 */
@IntegrationTest
class SalonClientEditIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	JdbcTemplate jdbc;

	private BookableSalon salon;

	private UUID cut;

	private UUID ayse;

	private TestUser ayseUser;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Müşteri Salonu");
		cut = salon.service("Cut", 60);
		ayseUser = api.signUp("Ayşe");
		ayse = salon.member("STAFF", ayseUser, salon.branchId);
		salon.skills(ayse, cut);
		salon.workingHours(ayse, salon.branchId, "10:00", "16:00");
	}

	@Test
	void ownersAndManagersEditWalkInRecordsAndTheEditIsAuditedWithoutPersonalData() throws Exception {
		UUID client = salon.walkIn("Walk-in Name");
		TestUser manager = api.signUp("Manager");
		salon.member("MANAGER", manager, salon.branchId);

		edit(salon.owner, client, "{\"displayName\": \"  Düzeltilmiş Ad  \", \"phone\": \"0532 765 43 21\"}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(client.toString()))
			.andExpect(jsonPath("$.displayName").value("Düzeltilmiş Ad"))
			.andExpect(jsonPath("$.phone").value("+905327654321"))
			.andExpect(jsonPath("$.linked").value(false));
		edit(manager, client, "{\"displayName\": \"Düzeltilmiş Ad\", \"phone\": null}").andExpect(status().isOk())
			.andExpect(jsonPath("$.phone").value(nullValue()));
		api.get(salon.owner.accessToken(), salon.path + "/clients/" + client)
			.andExpect(jsonPath("$.displayName").value("Düzeltilmiş Ad"))
			.andExpect(jsonPath("$.phone").value(nullValue()));

		var audit = jdbc.queryForList("""
				SELECT actor_user_id, details FROM audit_log
				WHERE action = 'booking.client.updated' AND entity_id = ? ORDER BY occurred_at
				""", client.toString());
		// Which fields changed, never their values (KVKK).
		assertThat(audit).extracting(row -> row.get("details")).containsExactly("displayName,phone", "phone");
		assertThat(audit).extracting(row -> row.get("actor_user_id")).containsExactly(salon.owner.id(), manager.id());
	}

	@Test
	void receptionistsEditOnlyClientsWithAnAppointmentInTheirBranches() throws Exception {
		UUID otherBranch = salon.addBranch();
		salon.offer(cut, otherBranch);
		UUID elif = UUID.fromString(read(api.post(salon.owner.accessToken(), salon.path + "/staff", """
				{"displayName": "Elif", "role": "STAFF", "bookable": true, "branchIds": ["%s"]}
				""".formatted(otherBranch)).andExpect(status().isCreated()), "$.id"));
		salon.skills(elif, cut);
		salon.workingHours(elif, otherBranch, "10:00", "16:00");
		TestUser receptionist = api.signUp("Receptionist");
		salon.member("RECEPTIONIST", receptionist, salon.branchId);
		UUID here = salon.walkIn("Here");
		UUID there = salon.walkIn("There");
		UUID nowhere = salon.walkIn("Nowhere");
		salon.bookAtSalon(salon.owner, here, ayse, at(DAY, "10:00"), cut).andExpect(status().isCreated());
		api.postWithKey(salon.owner.accessToken(), salon.path + "/appointments", """
				{"branchId": "%s", "clientId": "%s", "serviceIds": ["%s"], "start": "%s"}
				""".formatted(otherBranch, there, cut, at(DAY, "10:00"))).andExpect(status().isCreated());

		edit(receptionist, here, "{\"displayName\": \"Here Edited\"}").andExpect(status().isOk());
		edit(receptionist, there, "{\"displayName\": \"There Edited\"}").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CLIENT_NOT_FOUND"));
		edit(receptionist, nowhere, "{\"displayName\": \"Nowhere Edited\"}").andExpect(status().isNotFound());
	}

	@Test
	void stylistsCannotEditClients() throws Exception {
		UUID client = salon.walkIn("Stylist Client");
		salon.bookAtSalon(ayseUser, client, ayse, at(DAY, "10:00"), cut).andExpect(status().isCreated());

		edit(ayseUser, client, "{\"displayName\": \"Renamed\"}").andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_PERMISSION"));
	}

	@Test
	void accountLinkedRecordsShowAccountDataAndCannotBeEdited() throws Exception {
		TestUser customer = api.signUpCustomer("Linked Customer");
		salon.booked(customer, ayse, at(DAY, "10:00"), cut);
		UUID linked = jdbc.queryForObject("SELECT id FROM salon_client WHERE salon_id = ? AND user_id = ?", UUID.class,
				salon.salonId, customer.id());

		edit(salon.owner, linked, "{\"displayName\": \"Overwritten\"}").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CLIENT_LINKED_TO_ACCOUNT"));
		api.get(salon.owner.accessToken(), salon.path + "/clients/" + linked)
			.andExpect(jsonPath("$.displayName").value("Linked Customer"));
	}

	@Test
	void invalidEditsAreRejected() throws Exception {
		UUID client = salon.walkIn("Valid Client");
		edit(salon.owner, client, "{\"displayName\": \" \"}").andExpect(status().isBadRequest());
		edit(salon.owner, client, "{\"displayName\": \"" + "x".repeat(101) + "\"}").andExpect(status().isBadRequest());
		edit(salon.owner, client, "{\"displayName\": \"Name\", \"phone\": \"12\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PHONE_NUMBER"));
		api.get(salon.owner.accessToken(), salon.path + "/clients/" + client)
			.andExpect(jsonPath("$.displayName").value("Valid Client"));
	}

	@Test
	void clientsOfAnotherSalonAreNotFound() throws Exception {
		BookableSalon other = BookableSalon.create(api, "Başka Salon");
		UUID client = salon.walkIn("Foreign Client");

		api.put(other.owner.accessToken(), other.path + "/clients/" + client, "{\"displayName\": \"Hijack\"}")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CLIENT_NOT_FOUND"));
		api.put(other.owner.accessToken(), salon.path + "/clients/" + client, "{\"displayName\": \"Hijack\"}")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("SALON_NOT_FOUND"));
	}

	private ResultActions edit(TestUser user, UUID clientId, String json) throws Exception {
		return api.put(user.accessToken(), salon.path + "/clients/" + clientId, json);
	}

}

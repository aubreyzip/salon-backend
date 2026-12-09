package com.salon.booking.application;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.salon.BookableSalon;
import com.salon.IntegrationTest;
import com.salon.TestApi;
import com.salon.TestApi.TestUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.salon.BookableSalon.DAY;
import static com.salon.BookableSalon.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Every appointment write takes its staff member's lock before it reaches the exclusion constraint
 * (ADR-0013), so concurrent bookings of one staff member cannot deadlock each other. While another
 * transaction holds the lock, each write path waits for it, then completes.
 */
@IntegrationTest
class StaffLocksIntegrationTests {

	@Autowired
	TestApi api;

	@Autowired
	StaffLocks staffLocks;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Autowired
	JdbcTemplate jdbc;

	private final ExecutorService threads = Executors.newFixedThreadPool(2);

	private BookableSalon salon;

	private UUID cut;

	private UUID ayse;

	private UUID burak;

	@BeforeEach
	void createSalon() throws Exception {
		salon = BookableSalon.create(api, "Lock Salon");
		cut = salon.service("Cut", 60);
		ayse = salon.staff("Ayşe", "10:00", "14:00", cut);
		burak = salon.staff("Burak", "10:00", "14:00", cut);
	}

	@AfterEach
	void stopThreads() {
		threads.shutdownNow();
	}

	@Test
	void aCustomerBookingWaitsForItsStaffMembersLock() throws Exception {
		TestUser customer = api.signUpCustomer("Waiting Customer");

		MockHttpServletResponse response = whileLocked(ayse,
				() -> salon.book(customer, ayse, at(DAY, "10:00"), cut).andReturn().getResponse());

		assertThat(response.getStatus()).isEqualTo(201);
	}

	@Test
	void aSalonBookingWaitsForItsStaffMembersLock() throws Exception {
		UUID client = salon.walkIn("Waiting Walk-in");

		MockHttpServletResponse response = whileLocked(ayse,
				() -> salon.bookAtSalon(salon.owner, client, ayse, at(DAY, "10:00"), cut).andReturn().getResponse());

		assertThat(response.getStatus()).isEqualTo(201);
	}

	@Test
	void aCustomerRescheduleWaitsForItsStaffMembersLock() throws Exception {
		TestUser customer = api.signUpCustomer("Rescheduling Customer");
		UUID appointment = salon.booked(customer, ayse, at(DAY, "10:00"), cut);

		MockHttpServletResponse response = whileLocked(ayse,
				() -> api.postWithKey(customer.accessToken(), "/api/v1/me/appointments/" + appointment + "/reschedule",
						"{\"start\": \"" + at(DAY, "12:00") + "\"}").andReturn().getResponse());

		assertThat(response.getStatus()).isEqualTo(200);
	}

	@Test
	void aSalonRescheduleWaitsForTheNewStaffMembersLock() throws Exception {
		UUID appointment = salon.booked(api.signUpCustomer("Moved Customer"), ayse, at(DAY, "10:00"), cut);

		MockHttpServletResponse response = whileLocked(burak,
				() -> api.postWithKey(salon.owner.accessToken(), salon.path + "/appointments/" + appointment + "/reschedule",
						"{\"start\": \"" + at(DAY, "10:00") + "\", \"staffId\": \"" + burak + "\"}")
					.andReturn()
					.getResponse());

		assertThat(response.getStatus()).isEqualTo(200);
	}

	/**
	 * Holds the staff member's lock in another transaction, starts {@code write}, checks that it waits
	 * for the lock, then releases the lock and returns the write's response.
	 */
	private MockHttpServletResponse whileLocked(UUID staffId, Callable<MockHttpServletResponse> write)
			throws Exception {
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		Future<?> holder = threads.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			staffLocks.lock(staffId);
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}));
		try {
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
			Future<MockHttpServletResponse> response = threads.submit(write);

			await().atMost(Duration.ofSeconds(10)).until(() -> waitersFor(staffId) == 1);
			assertThat(response.isDone()).isFalse();

			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			return response.get(10, TimeUnit.SECONDS);
		}
		finally {
			release.countDown();
		}
	}

	/** Transactions waiting for the staff member's advisory lock (two-key form: classid, objid). */
	private long waitersFor(UUID staffId) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM pg_locks
				WHERE locktype = 'advisory' AND NOT granted AND objsubid = 2
				  AND classid = ?::oid AND objid = (?::bigint & 4294967295)::oid
				""", Long.class, StaffLocks.NAMESPACE, (long) staffId.hashCode());
	}

}

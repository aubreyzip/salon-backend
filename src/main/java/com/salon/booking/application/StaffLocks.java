package com.salon.booking.application;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The per-staff-member lock (ADR-0013): every booking and reschedule takes it last, right before it
 * writes the appointment, and holds it until commit. Concurrent writes for one staff member then reach
 * the exclusion constraint one at a time: the next one sees the winner's committed row and fails at
 * once. Without it, PostgreSQL deadlocks concurrent conflicting inserts (each waits for the other's
 * uncommitted row), and with several of them the immediate retries keep forming new cycles, one
 * detected per second, until every retry is spent.
 * <p>
 * A transaction-scoped advisory lock in the two-key space (namespace {@value #NAMESPACE}), which does
 * not overlap the single-key locks of other modules. A hash collision only serializes two staff
 * members' writes.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class StaffLocks {

	static final int NAMESPACE = 1;

	private final JdbcClient jdbc;

	StaffLocks(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Locks the staff member's appointment writes until the transaction ends. */
	void lock(UUID staffId) {
		jdbc.sql("SELECT pg_advisory_xact_lock(:namespace, :key)")
			.param("namespace", NAMESPACE)
			.param("key", staffId.hashCode())
			.query((rs, row) -> row)
			.list();
	}

}

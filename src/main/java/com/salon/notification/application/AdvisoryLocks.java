package com.salon.notification.application;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Transaction-scoped PostgreSQL advisory locks: serialize work on one appointment or branch across
 * listeners, jobs and instances. Released at commit or rollback. A hash collision only serializes
 * unrelated work.
 */
final class AdvisoryLocks {

	private AdvisoryLocks() {
	}

	static void lock(JdbcClient jdbc, UUID id) {
		jdbc.sql("SELECT pg_advisory_xact_lock(:key)")
			.param("key", id.getMostSignificantBits() ^ id.getLeastSignificantBits())
			.query((rs, row) -> row)
			.list();
	}

}

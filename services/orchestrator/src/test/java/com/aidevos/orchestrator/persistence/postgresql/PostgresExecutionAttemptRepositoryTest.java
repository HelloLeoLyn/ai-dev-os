package com.aidevos.orchestrator.persistence.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.aidevos.orchestrator.execution.ExecutionAttempt;
import com.aidevos.orchestrator.execution.ExecutionAttemptRecovery;
import com.aidevos.orchestrator.execution.ExecutionAttemptStatus;
import com.aidevos.orchestrator.job.JobLease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

@Testcontainers(disabledWithoutDocker = true)
class PostgresExecutionAttemptRepositoryTest {

	private static final Instant NOW = Instant.parse("2026-08-04T00:00:00Z");

	@Container
	static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

	private PostgresExecutionAttemptRepository repository;
	private PGSimpleDataSource dataSource;

	@BeforeEach
	void setUp() {
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl(POSTGRES.getJdbcUrl());
		dataSource.setUser(POSTGRES.getUsername());
		dataSource.setPassword(POSTGRES.getPassword());
		new PostgresDocumentStore(dataSource, new ObjectMapper());
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("DELETE FROM execution_attempts");
		}
		catch (SQLException exception) {
			throw new IllegalStateException(exception);
		}
		repository = new PostgresExecutionAttemptRepository(dataSource);
	}

	@Test
	void unfrozenAttemptIsStoredAsSqlNull() throws Exception {
		repository.save(new ExecutionAttempt("attempt-null", "job-null", 1));

		try (Connection connection = dataSource.getConnection();
				var statement = connection.prepareStatement(
					"SELECT route_snapshot IS NULL FROM execution_attempts WHERE id=?")) {
			statement.setString(1, "attempt-null");
			try (var result = statement.executeQuery()) {
				assertTrue(result.next());
				assertTrue(result.getBoolean(1));
			}
		}
	}

	@Test
	void nullAndLegacyEmptyJsonAllowFirstFreeze() throws Exception {
		ExecutionAttempt fromNull = new ExecutionAttempt("attempt-null", "job-null", 1);
		repository.save(fromNull);
		fromNull.freezeRouteSnapshot(snapshot("model-null"));
		repository.save(fromNull);

		ExecutionAttempt fromEmpty = new ExecutionAttempt("attempt-empty", "job-empty", 1);
		repository.save(fromEmpty);
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.executeUpdate("UPDATE execution_attempts SET route_snapshot='{}'::jsonb "
				+ "WHERE id='attempt-empty'");
		}
		fromEmpty.freezeRouteSnapshot(snapshot("model-empty"));
		repository.save(fromEmpty);

		assertEquals("model-null", repository.get("attempt-null").getRouteSnapshot().get("modelId"));
		assertEquals("model-empty", repository.get("attempt-empty").getRouteSnapshot().get("modelId"));
	}

	@Test
	void completeSnapshotRoundTripsAndSameValueIsIdempotent() {
		Map<String, Object> snapshot = snapshot("deepseek-v4-flash");
		ExecutionAttempt attempt = new ExecutionAttempt("attempt-roundtrip", "job-roundtrip", 1);
		attempt.freezeRouteSnapshot(snapshot);
		repository.save(attempt);
		repository.save(attempt);

		assertEquals(snapshot, repository.get("attempt-roundtrip").getRouteSnapshot());
	}

	@Test
	void differentNonEmptySnapshotConflicts() {
		ExecutionAttempt first = new ExecutionAttempt("attempt-conflict", "job-conflict", 1);
		first.freezeRouteSnapshot(snapshot("model-a"));
		repository.save(first);
		ExecutionAttempt second = new ExecutionAttempt("attempt-conflict", "job-conflict", 1);
		second.freezeRouteSnapshot(snapshot("model-b"));

		IllegalStateException failure = assertThrows(IllegalStateException.class,
			() -> repository.save(second));
		assertEquals("EXECUTION_ROUTE_SNAPSHOT_CONFLICT", failure.getMessage());
		assertEquals("model-a", repository.get("attempt-conflict").getRouteSnapshot().get("modelId"));
	}

	@Test
	void concurrentFirstFreezeAllowsExactlyOneValue() throws Exception {
		repository.save(new ExecutionAttempt("attempt-race", "job-race", 1));
		ExecutionAttempt first = new ExecutionAttempt("attempt-race", "job-race", 1);
		first.freezeRouteSnapshot(snapshot("model-a"));
		ExecutionAttempt second = new ExecutionAttempt("attempt-race", "job-race", 1);
		second.freezeRouteSnapshot(snapshot("model-b"));
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> firstResult = executor.submit(() -> saveAfter(start, first));
			Future<Boolean> secondResult = executor.submit(() -> saveAfter(start, second));
			start.countDown();
			assertFalse(firstResult.get().equals(secondResult.get()));
			assertTrue(List.of("model-a", "model-b").contains(repository.get("attempt-race")
				.getRouteSnapshot().get("modelId")));
		}
		finally {
			executor.shutdownNow();
		}
	}

	private boolean saveAfter(CountDownLatch start, ExecutionAttempt attempt) throws Exception {
		start.await();
		try {
			repository.save(attempt);
			return true;
		}
		catch (IllegalStateException exception) {
			assertEquals("EXECUTION_ROUTE_SNAPSHOT_CONFLICT", exception.getMessage());
			return false;
		}
	}

	private Map<String, Object> snapshot(String modelId) {
		return Map.of("routeId", "analyst-route", "modelId", modelId,
			"providerId", "deepseek", "baseUrl", "https://api.deepseek.com",
			"credentialRef", "DEEPSEEK_API_KEY", "executorType", "codex",
			"requestTimeout", 60, "routeVersion", 1);
	}

	@Test
	void saveAndGetRoundTrip() {
		ExecutionAttempt attempt = ExecutionAttempt.restore("attempt-1", "job-1", 1, null,
			ExecutionAttemptStatus.STARTING, null, null, null, null, null, 0, NOW, null, null);
		repository.save(attempt);

		ExecutionAttempt stored = repository.get("attempt-1");
		assertEquals("attempt-1", stored.getId());
		assertEquals("job-1", stored.getJobId());
		assertEquals(1, stored.getAttemptNo());
		assertEquals(ExecutionAttemptStatus.STARTING, stored.getStatus());
		assertEquals(NOW, stored.getCreatedAt());
		assertNull(repository.get("missing"));
	}

	@Test
	void saveUpdatesExistingAttempt() {
		ExecutionAttempt attempt = new ExecutionAttempt("attempt-1", "job-1", 1);
		attempt.markRunning(NOW);
		attempt.setExecutionId("exec-1");
		attempt.applyLease(new JobLease("worker-1", 1, NOW.plusSeconds(60)));
		repository.save(attempt);
		attempt.markSucceeded(NOW.plusSeconds(5));
		repository.save(attempt);

		ExecutionAttempt stored = repository.get("attempt-1");
		assertEquals(ExecutionAttemptStatus.SUCCEEDED, stored.getStatus());
		assertEquals("exec-1", stored.getExecutionId());
		assertEquals(NOW.plusSeconds(5), stored.getCompletedAt());
	}

	@Test
	void getByJobReturnsAttemptsOrderedByAttemptNo() {
		repository.save(new ExecutionAttempt("attempt-1", "job-1", 1));
		repository.save(new ExecutionAttempt("attempt-2", "job-1", 2));
		repository.save(new ExecutionAttempt("attempt-3", "job-2", 1));

		List<ExecutionAttempt> attempts = repository.getByJob("job-1");
		assertEquals(List.of("attempt-1", "attempt-2"),
			attempts.stream().map(ExecutionAttempt::getId).toList());
	}

	@Test
	void listActiveIncludesOnlyStartingAndRunning() {
		ExecutionAttempt starting = new ExecutionAttempt("attempt-1", "job-1", 1);
		ExecutionAttempt running = new ExecutionAttempt("attempt-2", "job-1", 2);
		running.markRunning(NOW);
		ExecutionAttempt succeeded = new ExecutionAttempt("attempt-3", "job-1", 3);
		succeeded.markRunning(NOW);
		succeeded.markSucceeded(NOW.plusSeconds(1));
		repository.save(starting);
		repository.save(running);
		repository.save(succeeded);

		assertEquals(List.of("attempt-1", "attempt-2"),
			repository.listActive().stream().map(ExecutionAttempt::getId).toList());
	}

	@Test
	void findAbandonedReturnsOnlyRunningAttemptsWithExpiredLease() {
		ExecutionAttempt expired = new ExecutionAttempt("attempt-1", "job-1", 1);
		expired.markRunning(NOW);
		expired.applyLease(new JobLease("worker-1", 1, NOW.minusSeconds(30)));

		ExecutionAttempt alive = new ExecutionAttempt("attempt-2", "job-1", 2);
		alive.markRunning(NOW);
		alive.applyLease(new JobLease("worker-1", 1, NOW.plusSeconds(30)));

		ExecutionAttempt noLease = new ExecutionAttempt("attempt-3", "job-1", 3);
		noLease.markRunning(NOW);

		repository.save(expired);
		repository.save(alive);
		repository.save(noLease);

		assertEquals(List.of("attempt-1"),
			repository.findAbandoned(NOW).stream().map(ExecutionAttempt::getId).toList());
	}

	@Test
	void recoveryMarksStaleAttemptRecoveryRequired() {
		ExecutionAttempt stale = new ExecutionAttempt("attempt-1", "job-1", 1);
		stale.markRunning(NOW);
		stale.applyLease(new JobLease("worker-1", 1, NOW.minusSeconds(30)));
		repository.save(stale);

		ExecutionAttemptRecovery recovery = new ExecutionAttemptRecovery(repository);
		int recovered = recovery.recoverStale(NOW);

		assertEquals(1, recovered);
		ExecutionAttempt stored = repository.get("attempt-1");
		assertEquals(ExecutionAttemptStatus.RECOVERY_REQUIRED, stored.getStatus());
		assertEquals(ExecutionAttemptRecovery.STALE_EXECUTION, stored.getFailureCode());
		assertEquals(NOW, stored.getCompletedAt());
		assertNull(stored.getLeaseOwner());
		assertTrue(repository.findAbandoned(NOW).isEmpty());
	}
}

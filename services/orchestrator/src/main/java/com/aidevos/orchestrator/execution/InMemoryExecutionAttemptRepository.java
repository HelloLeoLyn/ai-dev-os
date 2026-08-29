package com.aidevos.orchestrator.execution;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(prefix = "aidevos.persistence", name = "type", havingValue = "in-memory", matchIfMissing = true)
public class InMemoryExecutionAttemptRepository implements ExecutionAttemptRepository {

	private final Map<String, ExecutionAttempt> attempts = new ConcurrentHashMap<>();

	@Override
	public synchronized void save(ExecutionAttempt attempt) {
		ExecutionAttempt existing = attempts.get(attempt.getId());
		Map<String, Object> existingSnapshot = existing == null
			? Map.of() : existing.getRouteSnapshot();
		Map<String, Object> incomingSnapshot = attempt.getRouteSnapshot();
		if (!existingSnapshot.isEmpty() && !incomingSnapshot.isEmpty()
				&& !existingSnapshot.equals(incomingSnapshot)) {
			throw new IllegalStateException("EXECUTION_ROUTE_SNAPSHOT_CONFLICT");
		}
		ExecutionAttempt stored = copy(attempt);
		if (incomingSnapshot.isEmpty() && !existingSnapshot.isEmpty()) {
			stored.restoreRouteSnapshot(existingSnapshot);
		}
		attempts.put(attempt.getId(), stored);
	}

	private ExecutionAttempt copy(ExecutionAttempt source) {
		ExecutionAttempt copy = ExecutionAttempt.restore(source.getId(), source.getJobId(),
			source.getAttemptNo(), source.getExecutionId(), source.getStatus(),
			source.getLeaseOwner(), source.getLeaseToken(), source.getLeaseExpiresAt(),
			source.getHeartbeatAt(), source.getFailureCode(), source.getRecoveryCount(),
			source.getCreatedAt(), source.getStartedAt(), source.getCompletedAt());
		copy.restoreRouteSnapshot(source.getRouteSnapshot());
		return copy;
	}

	@Override
	public ExecutionAttempt get(String id) {
		return attempts.get(id);
	}

	@Override
	public List<ExecutionAttempt> getByJob(String jobId) {
		return attempts.values().stream()
			.filter(attempt -> attempt.getJobId().equals(jobId))
			.sorted(Comparator.comparingInt(ExecutionAttempt::getAttemptNo)
				.thenComparing(ExecutionAttempt::getId))
			.toList();
	}

	@Override
	public List<ExecutionAttempt> listActive() {
		return attempts.values().stream()
			.filter(attempt -> attempt.getStatus() == ExecutionAttemptStatus.STARTING
				|| attempt.getStatus() == ExecutionAttemptStatus.RUNNING)
			.sorted(Comparator.comparing(ExecutionAttempt::getCreatedAt)
				.thenComparing(ExecutionAttempt::getId))
			.toList();
	}

	@Override
	public List<ExecutionAttempt> findAbandoned(Instant now) {
		return attempts.values().stream()
			.filter(attempt -> attempt.getStatus() == ExecutionAttemptStatus.RUNNING)
			.filter(attempt -> attempt.getLeaseExpiresAt() != null
				&& attempt.getLeaseExpiresAt().isBefore(now))
			.sorted(Comparator.comparing(ExecutionAttempt::getCreatedAt)
				.thenComparing(ExecutionAttempt::getId))
			.toList();
	}
}

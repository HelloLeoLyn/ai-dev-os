package com.aidevos.orchestrator.recovery.projection;

import java.time.Instant;
import java.util.List;

import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.diagnosis.FailureCategory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryProjectionContractTest {

	@Test
	void projectsRunningApprovalRecoverableTerminalAndSuccessModes() {
		assertEquals(RecoveryMode.WAIT, projection(ProgressState.RUNNING, null, List.of()).recoveryMode());
		assertEquals(RecoveryMode.APPROVAL,
			projection(ProgressState.WAITING_HUMAN, null, List.of()).recoveryMode());
		assertEquals(RecoveryMode.RETRY, projection(ProgressState.FAILED_RECOVERABLE,
			blocker(FailureCategory.NETWORK, "NETWORK_ERROR"), List.of(action(RecoveryActionType.RETRY, true))).recoveryMode());
		assertEquals(RecoveryMode.STOP, projection(ProgressState.FAILED_TERMINAL,
			blocker(FailureCategory.MODEL, "AI_FINAL_ANSWER_REQUIRED"), List.of()).recoveryMode());
		RecoveryProjection success = projection(ProgressState.COMPLETED, null, List.of());
		assertEquals(RecoveryMode.NONE, success.recoveryMode());
		assertNull(success.blockerCode());
		assertNull(success.progressEvidence().lastProgressAt());
	}

	@Test
	void terminalStatesExposeNoEnabledStateChangingActions() {
		RecoveryProjection failed = projection(ProgressState.FAILED_TERMINAL,
			blocker(FailureCategory.MODEL, "AI_FINAL_ANSWER_REQUIRED"), List.of(
				action(RecoveryActionType.VIEW_DETAILS, true),
				action(RecoveryActionType.REFRESH, true),
				action(RecoveryActionType.CANCEL, true),
				action(RecoveryActionType.RETRY, true)));
		assertEquals(List.of(RecoveryActionType.VIEW_DETAILS, RecoveryActionType.REFRESH),
			failed.allowedActions().stream().map(AllowedAction::action).toList());

		RecoveryProjection completed = projection(ProgressState.COMPLETED, null, List.of(
			action(RecoveryActionType.VIEW_DETAILS, true),
			action(RecoveryActionType.CANCEL, true),
			action(RecoveryActionType.RESUME, true),
			action(RecoveryActionType.REPLAN, true)));
		assertTrue(completed.allowedActions().stream()
			.filter(action -> action.action() != RecoveryActionType.VIEW_DETAILS)
			.noneMatch(AllowedAction::enabled));
	}

	@Test
	void infrastructureFailureStopsAndDisablesRecoveryExecution() {
		RecoveryProjection projection = projection(ProgressState.FAILED_RECOVERABLE,
			blocker(FailureCategory.INFRASTRUCTURE, "DATABASE_UNAVAILABLE"),
			List.of(action(RecoveryActionType.RETRY, true), action(RecoveryActionType.VIEW_DETAILS, true)));
		assertEquals(RecoveryMode.STOP, projection.recoveryMode());
		assertFalse(projection.allowedActions().get(0).enabled());
		assertTrue(projection.allowedActions().get(1).enabled());
	}

	@Test
	void blockerBoundarySanitizesSecretsAndProviderResponse() {
		CurrentBlocker blocker = new CurrentBlocker("NETWORK_ERROR", FailureCategory.NETWORK,
			"Authorization: Bearer-secret", "https://alice:secret@example.test/path "
				+ "Proxy-Authorization=proxy-secret Provider raw response: private-body",
			Stage.EXECUTION, DeliveryFailureClass.RECOVERABLE, true);
		String exposed = blocker.summary() + blocker.detail() + blocker.rootCause();
		assertFalse(exposed.contains("Bearer-secret"));
		assertFalse(exposed.contains("alice:secret"));
		assertFalse(exposed.contains("proxy-secret"));
		assertFalse(exposed.contains("private-body"));
	}

	private RecoveryProjection projection(ProgressState state, CurrentBlocker blocker,
			List<AllowedAction> actions) {
		return RecoveryProjection.of("task-1", state == ProgressState.COMPLETED ? Stage.COMPLETE : Stage.EXECUTION,
			state, blocker, actions, new ProgressEvidence(null, null, null, null, 0, 0, null, null, null),
			new RecoveryPoint(Stage.EXECUTION, null, List.of(), List.of()));
	}

	private CurrentBlocker blocker(FailureCategory category, String code) {
		return new CurrentBlocker(code, category, code, code, Stage.EXECUTION,
			DeliveryFailureClass.RECOVERABLE, true, code, "manual", Instant.now());
	}

	private AllowedAction action(RecoveryActionType type, boolean enabled) {
		return new AllowedAction(type, enabled, "reason", false, false, true);
	}
}

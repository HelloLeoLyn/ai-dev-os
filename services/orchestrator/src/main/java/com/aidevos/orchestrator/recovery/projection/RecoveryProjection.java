package com.aidevos.orchestrator.recovery.projection;

import java.time.Instant;
import java.util.List;

import com.aidevos.orchestrator.diagnosis.FailureCategory;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 统一 Recovery Projection：对一个任意 task 回答
 * 当前在哪一步 / 处于什么状态 / 为什么 / 有哪些合法操作 / 从哪里恢复 / 哪些不重跑。
 *
 * 由 RecoveryProjectionService.getProjection(taskId) 生成，只读，不触发任何状态变更。
 */
public record RecoveryProjection(
		String taskId,
		Stage currentStage,
		ProgressState progressState,
		CurrentBlocker blocker,
		List<AllowedAction> allowedActions,
		ProgressEvidence progressEvidence,
		RecoveryPoint recoveryPoint,
		Instant generatedAt) {

	public RecoveryProjection {
		allowedActions = normalizeActions(progressState, blocker, allowedActions);
	}

	public static RecoveryProjection of(String taskId, Stage currentStage,
			ProgressState progressState, CurrentBlocker blocker,
			List<AllowedAction> allowedActions, ProgressEvidence progressEvidence,
			RecoveryPoint recoveryPoint) {
		return new RecoveryProjection(taskId, currentStage, progressState, blocker,
			allowedActions, progressEvidence, recoveryPoint, Instant.now());
	}

	@JsonProperty("currentStatus") public ProgressState currentStatus() { return progressState; }
	@JsonProperty("blockerCode") public String blockerCode() { return blocker == null ? null : blocker.code(); }
	@JsonProperty("category") public FailureCategory category() { return blocker == null ? null : blocker.category(); }
	@JsonProperty("sanitizedSummary") public String sanitizedSummary() { return blocker == null ? null : blocker.summary(); }
	@JsonProperty("exceptionType") public String exceptionType() { return blocker == null ? null : blocker.exceptionType(); }
	@JsonProperty("rootCause") public String rootCause() { return blocker == null ? null : blocker.rootCause(); }

	@JsonProperty("recoveryMode")
	public RecoveryMode recoveryMode() {
		if (progressState == ProgressState.COMPLETED) return RecoveryMode.NONE;
		if (progressState == ProgressState.WAITING_HUMAN) return RecoveryMode.APPROVAL;
		if (progressState == ProgressState.RUNNING || progressState == ProgressState.WAITING_SYSTEM
				|| progressState == ProgressState.WAITING_EXTERNAL
				|| progressState == ProgressState.SUSPECTED_STALL) return RecoveryMode.WAIT;
		if (progressState == ProgressState.FAILED_TERMINAL || mustStop(blocker)) return RecoveryMode.STOP;
		boolean retry = allowedActions.stream().anyMatch(action -> action.enabled()
			&& action.implemented() && (action.action() == RecoveryActionType.RETRY
				|| action.action() == RecoveryActionType.RESUME
				|| action.action().name().startsWith("RETRY_")));
		return retry ? RecoveryMode.RETRY : RecoveryMode.MANUAL;
	}

	private static List<AllowedAction> normalizeActions(ProgressState status,
			CurrentBlocker blocker, List<AllowedAction> actions) {
		if (status == ProgressState.FAILED_TERMINAL) {
			return actions.stream()
				.filter(action -> action.action() == RecoveryActionType.VIEW_DETAILS
					|| action.action() == RecoveryActionType.REFRESH)
				.toList();
		}
		if (status == ProgressState.COMPLETED) {
			return actions.stream().map(action -> isStateChanging(action.action())
				? new AllowedAction(action.action(), false, "Task is already terminal",
					action.requiresApproval(), action.destructive(), action.implemented())
				: action).toList();
		}
		if (!mustStop(blocker)) return List.copyOf(actions);
		return actions.stream().map(action -> isRecoveryExecution(action.action())
			? new AllowedAction(action.action(), false,
				"Infrastructure/database failures require manual intervention",
				action.requiresApproval(), action.destructive(), action.implemented())
			: action).toList();
	}

	private static boolean mustStop(CurrentBlocker blocker) {
		if (blocker == null) return false;
		if (blocker.category() == FailureCategory.INFRASTRUCTURE) return true;
		String code = ((blocker.code() == null ? "" : blocker.code()) + " "
			+ (blocker.errorCode() == null ? "" : blocker.errorCode())).toUpperCase();
		return code.contains("DATABASE") || code.contains("PERSISTENCE") || code.startsWith("DB_");
	}

	private static boolean isRecoveryExecution(RecoveryActionType action) {
		return action == RecoveryActionType.RETRY || action == RecoveryActionType.RESUME
			|| action.name().startsWith("RETRY_") || action == RecoveryActionType.REPLAN;
	}

	private static boolean isStateChanging(RecoveryActionType action) {
		return action != RecoveryActionType.WAIT && action != RecoveryActionType.REFRESH
			&& action != RecoveryActionType.VIEW_DETAILS;
	}
}

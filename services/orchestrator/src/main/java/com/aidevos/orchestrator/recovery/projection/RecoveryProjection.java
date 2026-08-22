package com.aidevos.orchestrator.recovery.projection;

import java.time.Instant;
import java.util.List;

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

	public static RecoveryProjection of(String taskId, Stage currentStage,
			ProgressState progressState, CurrentBlocker blocker,
			List<AllowedAction> allowedActions, ProgressEvidence progressEvidence,
			RecoveryPoint recoveryPoint) {
		return new RecoveryProjection(taskId, currentStage, progressState, blocker,
			allowedActions, progressEvidence, recoveryPoint, Instant.now());
	}
}

package com.aidevos.orchestrator.recovery.projection;

import java.util.List;

/**
 * 恢复点（V1-A 契约）：回答"每个操作会从哪里恢复"与"哪些已完成阶段不会重新执行"。
 *
 * @param stage            当前统一 Stage
 * @param resumeFrom       恢复/继续执行的起点（终态为 null）
 * @param completedStages  已完成阶段（按 pipeline bindings 推导，恢复时不会重新执行）
 * @param willRerunStages  恢复时会被重新执行的阶段（只重跑失败点本身，不重跑之前阶段）
 */
public record RecoveryPoint(
		Stage stage,
		Stage resumeFrom,
		List<Stage> completedStages,
		List<Stage> willRerunStages,
		List<Stage> skippedStages) {
	public RecoveryPoint(Stage stage, Stage resumeFrom, List<Stage> completedStages,
			List<Stage> willRerunStages) {
		this(stage, resumeFrom, completedStages, willRerunStages, List.of());
	}
}

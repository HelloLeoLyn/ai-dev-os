package com.aidevos.orchestrator.recovery;

import com.aidevos.orchestrator.recovery.projection.RecoveryActionType;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjection;

/**
 * 统一 Recovery Action 执行结果（V1-C）。
 *
 * - accepted=false：请求在 Dispatcher 校验阶段被拒绝（action 不存在 / 未实现 / 已禁用）
 * - accepted=true, executed=false：校验通过但执行未发生（并发 recovery 进行中 / authority fail-closed）
 * - accepted=true, executed=true：action 已交给既有 authority 执行
 *
 * before / after 均为最新投影：UI 只需用 after 更新页面，不必猜下一状态。
 * correlationId：现有审计无对外 correlation 能力，V1-C 不硬造（null）。
 */
public record ActionExecutionResult(
		String taskId,
		RecoveryActionType action,
		boolean accepted,
		boolean executed,
		String message,
		RecoveryProjection before,
		RecoveryProjection after,
		String authority,
		String correlationId) {

	public static ActionExecutionResult rejected(String taskId, RecoveryActionType action,
			String message, RecoveryProjection before, String authority) {
		return new ActionExecutionResult(taskId, action, false, false, message, before,
			before, authority, null);
	}

	public static ActionExecutionResult skipped(String taskId, RecoveryActionType action,
			String message, RecoveryProjection before, String authority) {
		return new ActionExecutionResult(taskId, action, true, false, message, before,
			before, authority, null);
	}
}

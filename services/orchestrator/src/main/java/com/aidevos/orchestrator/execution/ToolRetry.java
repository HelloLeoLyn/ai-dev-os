package com.aidevos.orchestrator.execution;

import com.aidevos.orchestrator.execution.tool.ToolExecutionResult;

/**
 * PHASE-1A-CLOSURE：TOOL_STEP 单次可重试失败的快照。
 * 保留失败时刻的原始结果，供调度层回放 RunExecutionState 记录与
 * 守卫审计事件（EXECUTION_RETRY）——语义与旧 PlanScheduler 内联循环一致。
 *
 * @param failureClass   确定性失败分类
 * @param attemptNumber  第几次尝试（0 起）
 * @param failedResult   触发本次重试的失败结果
 */
public record ToolRetry(FailureClass failureClass, int attemptNumber,
		ToolExecutionResult failedResult) {
}

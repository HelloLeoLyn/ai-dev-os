package com.aidevos.orchestrator.execution;

import java.util.List;

import com.aidevos.orchestrator.execution.tool.ToolExecutionResult;

/**
 * PHASE-1A-CLOSURE：ExecutionEngine.executeToolStep 的返回。
 * 执行 + 记录已由 ExecutionEngine 完成；调度层据此推进 StepRun/PlanRun
 * 状态机，并回放重试期间的运行状态记录与审计。
 *
 * @param result    最终工具执行结果（成功或最后一次失败）
 * @param retries   期间发生的可重试失败快照（顺序保持）
 * @param recordId  已持久化的 ExecutionRecord ID（无记录时为 null）
 */
public record ToolStepOutcome(ToolExecutionResult result, List<ToolRetry> retries,
		String recordId) {
}

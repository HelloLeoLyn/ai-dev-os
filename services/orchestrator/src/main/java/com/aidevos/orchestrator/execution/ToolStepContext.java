package com.aidevos.orchestrator.execution;

/**
 * PHASE-1A-CLOSURE：TOOL_STEP 业务记录的元数据上下文。
 * 由 PlanScheduler（调度层）构建并传入 ExecutionEngine（唯一写入者），
 * 保证 ExecutionRecord 的生成与保存只在 ExecutionEngine 内发生。
 *
 * @param taskId            任务 ID（PlanRun.originalTaskId）
 * @param agentName         步骤分配的 agent（可为 null）
 * @param operation         工具名（toolName）
 * @param planRunId         PlanRun ID
 * @param stepRunId         StepRun ID
 * @param attemptId         StepAttempt ID
 * @param workingDirectory  工具实际工作目录（模块级目录，优先于 workspace root）
 * @param validationProfile 验证档（FAST/FULL）
 */
public record ToolStepContext(String taskId, String agentName, String operation,
		String planRunId, String stepRunId, String attemptId, String workingDirectory,
		String validationProfile) {
}

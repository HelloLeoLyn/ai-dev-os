package com.aidevos.orchestrator.observability;

import java.util.List;

import com.aidevos.orchestrator.metrics.agent.TaskExecutionMetrics;
import com.aidevos.orchestrator.observability.usage.UsageSummary;
import com.aidevos.orchestrator.timeline.UnifiedTimeline;

/**
 * PHASE-1A-LEGACY-STACK-REMOVAL：Task 观测投影，只含 canonical Authority 数据。
 * 旧栈字段（sessions / orchestration / approvals / optimizations / adaptive /
 * goals / collaboration）已删除——前端零渲染且运行时零数据。
 */
public record TaskObservability(
		String taskId,
		String taskStatus,
		UnifiedTimeline timeline,
		List<TraceRecord> traces,
		TaskExecutionMetrics agent,
		List<TraceRecord> toolTraces,
		UsageSummary usage) {
}

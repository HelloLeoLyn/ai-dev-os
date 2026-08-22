package com.aidevos.orchestrator.recovery.projection;

/**
 * V1-E：progress signal 来源（ProgressEvidence.progressSource）。
 *
 * 用于解释"为什么判定 RUNNING / SUSPECTED_STALL"：
 * - ENTITY_UPDATE：实体状态/更新时间戳（如 RemoteBranchRecord.updatedAt）
 * - AUDIT_EVENT：审计/时间线事件
 * - PROCESS：进程状态（executor 心跳/输出）
 * - PROVIDER：外部 provider 状态（CI 等）
 * - NONE：当前无可用信号（不伪造，不据此判 stall）
 */
public enum ProgressSource {
	ENTITY_UPDATE,
	AUDIT_EVENT,
	PROCESS,
	PROVIDER,
	NONE
}

package com.aidevos.orchestrator.recovery.projection;

import java.time.Duration;
import java.time.Instant;

/**
 * 进度证据（V1-A 契约 + V1-E 补齐）：判定"慢"与"卡死"的全部输入。
 *
 * 规则（V1-E 收口）：
 * - 有明确 progress                                   -> RUNNING / WAIT
 * - 暂无 progress 但未达 soft threshold               -> 仍 RUNNING / WAIT
 * - 超过 soft threshold 且无 progress                 -> SUSPECTED_STALL（不是 FAILED）
 * - 明确 process timeout / exit / 持久化失败           -> FAILED / BLOCKED
 * - 人工 Gate                                        -> WAITING_HUMAN，永不判 stall
 * - 禁止仅根据 elapsed time 判 FAILED。
 *
 * @param startedAt        当前阶段开始时间
 * @param lastProgressAt   最近一次进度更新（实体 updatedAt / audit / 状态迁移）
 * @param lastHeartbeatAt  最近一次心跳（execution heartbeat；V1-F 接入）
 * @param expectedTimeout  当前阶段预期超时（如 push 60s），null = 未定义
 * @param attempt          当前尝试次数（RecoveryAttempt budget）
 * @param maxAttempts      允许的最大尝试次数
 * @param externalState    外部系统状态（CI_RUNNING / PUSHING / 审批状态 / task 状态）
 * @param lastError        最近一次错误
 * @param progressSource   progress 信号来源（ENTITY_UPDATE/AUDIT_EVENT/PROCESS/PROVIDER/NONE）
 */
public record ProgressEvidence(
		Instant startedAt,
		Instant lastProgressAt,
		Instant lastHeartbeatAt,
		Duration expectedTimeout,
		int attempt,
		int maxAttempts,
		String externalState,
		String lastError,
		ProgressSource progressSource) {

	public static ProgressEvidence of(Instant startedAt, Instant lastProgressAt,
			Instant lastHeartbeatAt, Duration expectedTimeout, int attempt, int maxAttempts,
			String externalState, String lastError) {
		return new ProgressEvidence(startedAt, lastProgressAt, lastHeartbeatAt,
			expectedTimeout, attempt, maxAttempts, externalState, lastError,
			ProgressSource.NONE);
	}
}

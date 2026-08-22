	package com.aidevos.orchestrator.recovery.projection;

import org.springframework.stereotype.Component;

/**
 * V1-E：Operation Profile / Stage Threshold（集中定义，不散落 magic number）。
 *
 * 语义（§3）：softStall = "无任何 progress 超过该时长 → SUSPECTED_STALL" 的软阈值，
 * 不是 SLA，不是"预估时长"，绝不直接判 FAILED。无 profile 的阶段（人工 gate /
 * CI 外部 / 终态）不判 stall。
 */
@Component
public record StallPolicy() {

	/** REMOTE_PUSH 既有 CommandExecutor hard timeout（PUSH-EVIDENCE-CLOSEOUT）。 */
	public static final java.time.Duration PUSH_HARD_TIMEOUT = java.time.Duration.ofSeconds(60);

	private static final java.time.Duration PLANNING_SOFT = java.time.Duration.ofMinutes(2);
	private static final java.time.Duration CODE_GENERATION_SOFT = java.time.Duration.ofMinutes(5);
	private static final java.time.Duration EXECUTION_SOFT = java.time.Duration.ofMinutes(5);
	private static final java.time.Duration VALIDATION_SOFT = java.time.Duration.ofMinutes(5);
	private static final java.time.Duration REMOTE_PUSH_SOFT = java.time.Duration.ofSeconds(30);
	private static final java.time.Duration PULL_REQUEST_SOFT = java.time.Duration.ofSeconds(30);

	/**
	 * CI poll 证据的 stall 阈值：poller 默认 15s 一次；超过 2m（约 8 次轮询）
	 * 无任何 poll 证据才允许 SUSPECTED_STALL（仅当 lastPolledAt 存在）。
	 */
	private static final java.time.Duration CI_POLL_STALE = java.time.Duration.ofMinutes(2);

	/**
	 * EXECUTION 心跳软阈值：默认 heartbeat interval = lease/3 = 10m；
	 * 阈值必须大于心跳间隔，避免健康长任务被误判（≈1.5× 心跳间隔）。
	 */
	private static final java.time.Duration EXECUTION_HEARTBEAT_SOFT = java.time.Duration.ofMinutes(15);

	/**
	 * 阶段软阈值。返回 null = 该阶段不判 stall：
	 * - 人工 gate（PLAN_APPROVAL/REVIEW/QUALITY_GATE/CHANGE 审批态）永不 stall
	 * - CI 由外部 provider/poll 状态判断（V1-E 无持久化 poll 时间戳，不判）
	 * - COMPLETE 终态
	 */
	public java.time.Duration softStall(Stage stage) {
		if (stage == null) {
			return null;
		}
		return switch (stage) {
			case PLANNING -> PLANNING_SOFT;
			case CODE_GENERATION, EXECUTION -> EXECUTION_HEARTBEAT_SOFT;
			case VALIDATION -> VALIDATION_SOFT;
			case REMOTE_PUSH, PULL_REQUEST -> REMOTE_PUSH_SOFT;
			default -> null;
		};
	}

	/** CI poll 证据的 stall 阈值（provider RUNNING 但 poller 长期无证据时使用）。 */
	public java.time.Duration ciPollStale() {
		return CI_POLL_STALE;
	}
}

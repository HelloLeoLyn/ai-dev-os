package com.aidevos.orchestrator.recovery.projection;

/**
 * 一个合法操作的投影（V1-A 契约）。
 *
 * @param action           动作类型
 * @param enabled          当前状态下是否允许（enabled = implemented && 状态合法）
 * @param reason           为什么 enabled / disabled（必须可解释）
 * @param requiresApproval 执行前是否需要人工审批
 * @param destructive      是否破坏性（如 CANCEL）
 * @param implemented      V1-A 是否已有可执行 authority（false 时禁止宣称可执行）
 */
public record AllowedAction(
		RecoveryActionType action,
		boolean enabled,
		String reason,
		boolean requiresApproval,
		boolean destructive,
		boolean implemented) {
}

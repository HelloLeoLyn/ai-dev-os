package com.aidevos.orchestrator.recovery.projection;

/**
 * Projection 层 fail-closed 异常：
 * - TASK_ID_REQUIRED：taskId 缺失
 * - TASK_NOT_FOUND：task 不存在（controller 映射为 404）
 * 数据不一致（如 task 终态与 delivery 终态冲突）不抛异常，返回
 * STATE_CORRUPTION blocker 的 FAILED_TERMINAL projection（fail-closed，不提供恢复动作）。
 */
public class RecoveryProjectionException extends RuntimeException {

	private final String code;

	public RecoveryProjectionException(String code, String message) {
		super(message);
		this.code = code;
	}

	public String getCode() {
		return code;
	}
}

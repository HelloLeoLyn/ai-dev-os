package com.aidevos.orchestrator.recovery.projection;

/**
 * Unified progress interpretation for any task (V1-A contract).
 *
 * Interpretation rules (V1-A, no full heartbeat yet):
 * - RUNNING + healthy progress evidence          -> RUNNING
 * - RUNNING + no new progress but not yet stale  -> RUNNING (never FAILED from elapsed time alone)
 * - explicit stale/heartbeat/timeout evidence    -> SUSPECTED_STALL
 * - persisted process timeout / exit / failure   -> FAILED_RECOVERABLE | FAILED_TERMINAL
 */
public enum ProgressState {
	/** 正常执行中（有进展或尚未达到 stall 判定条件） */
	RUNNING,
	/** 正常等待：系统内部组件（validation、本地工具） */
	WAITING_SYSTEM,
	/** 正常等待：人工决策（审批 gate） */
	WAITING_HUMAN,
	/** 正常等待：外部系统（CI、远程 push、远程仓库） */
	WAITING_EXTERNAL,
	/** 疑似卡住：存在明确 stale/heartbeat/timeout evidence，尚未确认失败 */
	SUSPECTED_STALL,
	/** 明确阻塞：人工或外部条件必须满足才能继续（非失败） */
	BLOCKED,
	/** 失败但可恢复（transient / recoverable，有安全 retry 入口） */
	FAILED_RECOVERABLE,
	/** 失败且不可自动恢复（human-required / fatal / 数据不一致 fail-closed） */
	FAILED_TERMINAL,
	/** 完成（终态，无恢复动作） */
	COMPLETED
}

package com.aidevos.orchestrator.recovery.projection;

/**
 * 统一 Stage Catalog（V1-A 占位契约）：覆盖 Planning → Delivery 全流程。
 *
 * 不是新的状态机：只做统一投影命名空间。与既有状态机的映射见 StageCatalog：
 * - DeliveryStage（delivery 包）-> Stage（本枚举）
 * - TaskStatus / PlanRunStatus（无 delivery pipeline 阶段）-> 前置阶段占位
 */
public enum Stage {
	// ---- 前置阶段（无 delivery pipeline 时占位）----
	PLANNING,
	PLAN_APPROVAL,
	WORKSPACE_PREPARATION,
	CODE_GENERATION,
	EXECUTION,
	REVIEW,
	PROMOTION,
	// ---- Delivery 全流程（映射 DeliveryStage）----
	CHANGE,
	VALIDATION,
	QUALITY_GATE,
	COMMIT,
	REMOTE_PUSH,
	PULL_REQUEST,
	CI,
	COMPLETE
}

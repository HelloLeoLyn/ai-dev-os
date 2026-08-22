package com.aidevos.orchestrator.recovery.projection;

/**
 * Unified recovery action vocabulary (V1-A placeholder contract).
 *
 * V1-A 只声明动作语义；统一 POST 执行 API 留到 V1-C。每个动作的
 * implemented / enabled 由 ActionCatalog + RecoveryProjectionService 决定：
 * 未实现的动作必须返回 implemented=false, enabled=false，不得假装可执行。
 */
public enum RecoveryActionType {
	/** 无需干预，等待系统自动推进（informational，不可执行） */
	WAIT,
	/** 重新读取最新 projection（只读） */
	REFRESH,
	/** 查看失败详情 / 诊断（只读） */
	VIEW_DETAILS,
	/** 批准当前人工 gate（push 审批 / quality gate / plan approval） */
	APPROVE,
	/** 拒绝当前人工 gate */
	REJECT,
	/** 通用重试（按 blocker 路由到既有 retry authority） */
	RETRY,
	/** 从失败点恢复继续（delivery resume / plan resume） */
	RESUME,
	/** 重跑验证（不重跑 coding/commit） */
	RETRY_VALIDATION,
	/** 重跑提交（不重跑 validation 之前的阶段） */
	RETRY_COMMIT,
	/** 重试远程 push（不重跑 commit/validation/change） */
	RETRY_PUSH,
	/** 重试创建/更新 Pull Request（不重跑 push 之前的阶段） */
	RETRY_PR,
	/** 重新检查 CI 状态（不重跑 push/commit） */
	RECHECK_CI,
	/** 取消任务（destructive） */
	CANCEL,
	// ---- V1-D 显式化/新增占位 ----
	/** 开始 Change 评审（ChangeSet CREATED -> REVIEWING） */
	START_REVIEW,
	/** 推进 ExecutionWorkspace（COMPLETED/PROMOTION_FAILED -> PROMOTED） */
	PROMOTE,
	/** 重试 Promotion（占位；promote() 已覆盖 PROMOTION_FAILED 重试，无独立 authority） */
	RETRY_PROMOTION,
	/** 重新规划（占位；无安全 authority） */
	REPLAN,
	/** 批准计划（PlanApprovalService） */
	APPROVE_PLAN,
	/** 批准 Change（ChangeService.approve） */
	APPROVE_CHANGE,
	/** 批准 Quality Gate（QualityGateService.approve） */
	APPROVE_QUALITY_GATE,
	/** 批准 Remote Push（RemotePushApprovalService.approve） */
	APPROVE_REMOTE_PUSH
}

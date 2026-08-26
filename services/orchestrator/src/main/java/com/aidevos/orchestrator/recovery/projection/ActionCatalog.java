package com.aidevos.orchestrator.recovery.projection;

import java.util.Map;

import com.aidevos.orchestrator.recovery.RecoveryAction;
import org.springframework.stereotype.Component;

/**
 * V1-C：Action 真实能力表。
 *
 * implemented=true 表示 Dispatcher 已接通安全 authority（V1-C 唯一路由层）；
 * recoveryAction 表示经 RecoveryCoordinator 显式执行入口路由的既有 RecoveryAction；
 * 未接通的一律 implemented=false（RETRY_COMMIT / RETRY_PR / RECHECK_CI / RETRY_VALIDATION）。
 *
 * RETRY_VALIDATION 在 V1-C 降级为 false：现有 authority（RecoveryCoordinator ->
 * ValidationService.startDelivery）只创建新 ValidationRun，不会把 pipeline 从
 * 已绑定的 FAILED run 重绑到新 run（reconcile 短路 FAILED），无法安全满足
 * "retry 后 Delivery 继续推进" 语义 —— 按 §五 保持 implemented=false 并报告。
 */
@Component
public class ActionCatalog {

	/** 动作实现规格。recoveryAction 非空 = 经 RecoveryCoordinator.executeExplicit 路由。 */
	public record ActionSpec(
			RecoveryActionType type,
			boolean implemented,
			boolean destructive,
			boolean requiresApproval,
			String authority,
			RecoveryAction recoveryAction) {
	}

	private static final Map<RecoveryActionType, ActionSpec> SPECS = Map.ofEntries(
		Map.entry(RecoveryActionType.WAIT, new ActionSpec(RecoveryActionType.WAIT,
			true, false, false, "no-op: Dispatcher 返回当前 projection，无状态变更", null)),
		Map.entry(RecoveryActionType.REFRESH, new ActionSpec(RecoveryActionType.REFRESH,
			true, false, false, "只读：重新生成 projection", null)),
		Map.entry(RecoveryActionType.VIEW_DETAILS, new ActionSpec(RecoveryActionType.VIEW_DETAILS,
			true, false, false, "只读：projection / FailureDiagnosisService 详情", null)),
		Map.entry(RecoveryActionType.APPROVE, new ActionSpec(RecoveryActionType.APPROVE,
			true, false, false, "按 currentStage 路由：QUALITY_GATE -> QualityGateService.approve；REMOTE_PUSH -> RemotePushApprovalService.approve；其余 fail-closed", null)),
		Map.entry(RecoveryActionType.REJECT, new ActionSpec(RecoveryActionType.REJECT,
			true, false, false, "按 currentStage 路由：QUALITY_GATE -> QualityGateService.reject；REMOTE_PUSH -> RemotePushApprovalService.reject；其余 fail-closed", null)),
		Map.entry(RecoveryActionType.RETRY, new ActionSpec(RecoveryActionType.RETRY,
			true, false, false, "RecoveryCoordinator -> TaskCenterService.retryExecution -> PlanScheduler.decideIntervention(RETRY)", RecoveryAction.RETRY_EXECUTION)),
		Map.entry(RecoveryActionType.RESUME, new ActionSpec(RecoveryActionType.RESUME,
			true, false, false, "RecoveryCoordinator.executeExplicit(RETRY_DELIVERY) -> DeliveryPipelineService.resumeFromFailure + advance", RecoveryAction.RETRY_DELIVERY)),
		Map.entry(RecoveryActionType.RETRY_VALIDATION, new ActionSpec(RecoveryActionType.RETRY_VALIDATION,
			true, false, false, "RecoveryCoordinator.executeExplicit(RETRY_VALIDATION) -> DeliveryPipelineService.retryValidation（V1-D：解绑 FAILED run + 新 run + rebind + advance）", RecoveryAction.RETRY_VALIDATION)),
		Map.entry(RecoveryActionType.RETRY_COMMIT, new ActionSpec(RecoveryActionType.RETRY_COMMIT,
			false, false, false, "无独立 commit retry authority", null)),
		Map.entry(RecoveryActionType.RETRY_PUSH, new ActionSpec(RecoveryActionType.RETRY_PUSH,
			true, false, false, "RecoveryCoordinator.executeExplicit(RETRY_DELIVERY) -> resumeFromFailure -> reconcile -> PUSHING -> 新 Remote Push Approval -> WAITING（不直接 git push）", RecoveryAction.RETRY_DELIVERY)),
		Map.entry(RecoveryActionType.RETRY_PR, new ActionSpec(RecoveryActionType.RETRY_PR,
			false, false, false, "无独立 PR retry authority", null)),
		Map.entry(RecoveryActionType.RECHECK_CI, new ActionSpec(RecoveryActionType.RECHECK_CI,
			false, false, false, "无独立 CI recheck authority（CiService.check 接线延后）", null)),
		Map.entry(RecoveryActionType.CANCEL, new ActionSpec(RecoveryActionType.CANCEL,
			true, true, false, "TaskCenterService.cancel（破坏性，用户主动触发）", null)),
		// ---- V1-D 显式化动作（保持 legacy APPROVE/REJECT 兼容） ----
		Map.entry(RecoveryActionType.START_REVIEW, new ActionSpec(RecoveryActionType.START_REVIEW,
			true, false, false, "ChangeService.startReview(changeId)", null)),
		Map.entry(RecoveryActionType.PROMOTE, new ActionSpec(RecoveryActionType.PROMOTE,
			true, false, false, "ExecutionWorkspacePromotionService.promote(taskId)", null)),
		Map.entry(RecoveryActionType.RETRY_PROMOTION, new ActionSpec(RecoveryActionType.RETRY_PROMOTION,
			false, false, false, "占位：promote() 已覆盖 PROMOTION_FAILED 重试，无独立 authority", null)),
		Map.entry(RecoveryActionType.REPLAN, new ActionSpec(RecoveryActionType.REPLAN,
			false, false, false, "占位：无安全 replan authority（RecoveryCoordinator.replan 为 manual）", RecoveryAction.REPLAN)),
		Map.entry(RecoveryActionType.APPROVE_PLAN, new ActionSpec(RecoveryActionType.APPROVE_PLAN,
			true, false, false, "PlanApprovalService.approve(task.approvalId, reviewer)", null)),
		Map.entry(RecoveryActionType.APPROVE_CHANGE, new ActionSpec(RecoveryActionType.APPROVE_CHANGE,
			true, false, false, "ChangeService.approve(changeId, reviewer)", null)),
		Map.entry(RecoveryActionType.APPROVE_QUALITY_GATE, new ActionSpec(RecoveryActionType.APPROVE_QUALITY_GATE,
			true, false, false, "QualityGateService.approve(gateId, reviewer, comment)", null)),
		Map.entry(RecoveryActionType.APPROVE_REMOTE_PUSH, new ActionSpec(RecoveryActionType.APPROVE_REMOTE_PUSH,
			true, false, false, "RemotePushApprovalService.approve(approvalId)", null)));

	public ActionSpec spec(RecoveryActionType type) {
		ActionSpec spec = SPECS.get(type);
		if (spec == null) {
			throw new IllegalArgumentException("Unknown recovery action type: " + type);
		}
		return spec;
	}
}

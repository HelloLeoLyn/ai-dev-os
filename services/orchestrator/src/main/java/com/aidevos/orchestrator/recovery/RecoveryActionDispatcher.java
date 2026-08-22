package com.aidevos.orchestrator.recovery;

import java.util.List;
import java.util.Map;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryPipelineService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.remote.RemotePushApprovalService;
import com.aidevos.orchestrator.recovery.projection.ActionCatalog;
import com.aidevos.orchestrator.recovery.projection.AllowedAction;
import com.aidevos.orchestrator.recovery.projection.RecoveryActionType;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjection;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjectionService;
import com.aidevos.orchestrator.recovery.projection.Stage;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import org.springframework.stereotype.Service;

/**
 * V1-C 统一 Recovery Action Dispatcher —— 唯一动作路由层。
 *
 * 固定执行流程（§一）：
 * 1. getProjection(taskId)（最新投影，解决 UI stale state）
 * 2. 在 allowedActions 中查 action；不存在 / implemented=false / enabled=false -> reject
 * 3. destructive / requiresApproval 按既有 authority 语义处理
 * 4. dispatch 到既有 authority（本类只做 RecoveryActionType -> Existing Authority 映射）
 * 5. authority 执行（既有状态机推进 / 持久化 / audit）
 * 6. 重新 getProjection(taskId)
 * 7. 返回 ActionExecutionResult(before + after)
 *
 * 禁止：直接改 aggregate status、自己 markSuccess/markFailed、创建
 * Commit/RemoteBranch/PR/CI、复制 Delivery transition、绕过 Approval、taskId 特判。
 *
 * 页面/调用方不再需要知道该调 resume、advance、recovery/evaluate 还是其他具体 API。
 */
@Service
public class RecoveryActionDispatcher {

	private final RecoveryProjectionService projectionService;
	private final RecoveryCoordinator recoveryCoordinator;
	private final DeliveryPipelineService deliveryPipelineService;
	private final RemotePushApprovalService remotePushApprovalService;
	private final QualityGateService qualityGateService;
	private final TaskCenterService taskCenterService;
	private final AuditService auditService;
	private final ActionCatalog actionCatalog;
	private final ChangeService changeService;
	private final PlanApprovalService planApprovalService;
	private final ExecutionWorkspacePromotionService promotionService;

	public RecoveryActionDispatcher(RecoveryProjectionService projectionService,
			RecoveryCoordinator recoveryCoordinator,
			DeliveryPipelineService deliveryPipelineService,
			RemotePushApprovalService remotePushApprovalService,
			QualityGateService qualityGateService,
			TaskCenterService taskCenterService,
			AuditService auditService,
			ActionCatalog actionCatalog,
			ChangeService changeService,
			PlanApprovalService planApprovalService,
			ExecutionWorkspacePromotionService promotionService) {
		this.projectionService = projectionService;
		this.recoveryCoordinator = recoveryCoordinator;
		this.deliveryPipelineService = deliveryPipelineService;
		this.remotePushApprovalService = remotePushApprovalService;
		this.qualityGateService = qualityGateService;
		this.taskCenterService = taskCenterService;
		this.auditService = auditService;
		this.actionCatalog = actionCatalog;
		this.changeService = changeService;
		this.planApprovalService = planApprovalService;
		this.promotionService = promotionService;
	}

	public ActionExecutionResult execute(String taskId, RecoveryActionType action) {
		if (action == null) {
			throw new IllegalArgumentException("action is required");
		}
		// 1. 最新投影（每次 POST 都重新读取，不信任调用方缓存的旧状态）
		RecoveryProjection before = projectionService.getProjection(taskId);
		String authority = actionCatalog.spec(action).authority();

		// 2. AllowedAction 校验
		AllowedAction allowed = find(before.allowedActions(), action);
		if (allowed == null) {
			auditRejected(taskId, action, before, authority,
				"Action not allowed in current state");
			return ActionExecutionResult.rejected(taskId, action,
				"Action " + action + " is not allowed in current state ("
					+ before.progressState() + ")", before, authority);
		}
		if (!allowed.implemented()) {
			auditRejected(taskId, action, before, authority, "Action not implemented");
			return ActionExecutionResult.rejected(taskId, action,
				"Action " + action + " is not implemented (fail-closed)", before, authority);
		}
		if (!allowed.enabled()) {
			auditRejected(taskId, action, before, authority, "Action disabled: " + allowed.reason());
			return ActionExecutionResult.rejected(taskId, action,
				"Action " + action + " is disabled: " + allowed.reason(), before, authority);
		}

		// 3. dispatch（WAIT/REFRESH/VIEW_DETAILS 为只读/no-op）
		auditService.taskEvent(EventType.RECOVERY_STARTED, taskId,
			stageName(before), before.progressState().name(),
			"Recovery action dispatched: " + action,
			Map.of("action", action.name(), "authority", authority,
				"beforeStage", stageName(before), "beforeState", before.progressState().name(),
				"explicit", true));
		try {
			String message = dispatch(taskId, action, before);
			RecoveryProjection after = projectionService.getProjection(taskId);
			auditService.taskEvent(EventType.RECOVERY_SUCCEEDED, taskId,
				stageName(before), stageName(after),
				"Recovery action completed: " + action,
				Map.of("action", action.name(), "authority", authority,
					"beforeStage", stageName(before), "beforeState", before.progressState().name(),
					"afterStage", stageName(after), "afterState", after.progressState().name(),
					"result", message, "explicit", true));
			return new ActionExecutionResult(taskId, action, true, true, message,
				before, after, authority, null);
		}
		catch (RuntimeException exception) {
			// 4. 失败语义：不覆盖原始业务 failure；重新投影（authority 已持久化最新状态），
			//    底层 reason 保留在 message / audit，禁止统一覆盖成 "Recovery action failed"
			RecoveryProjection after = projectionService.getProjection(taskId);
			auditService.taskEvent(EventType.RECOVERY_FAILED, taskId,
				stageName(before), stageName(after),
				"Recovery action failed: " + exception.getMessage(),
				Map.of("action", action.name(), "authority", authority,
					"beforeStage", stageName(before), "beforeState", before.progressState().name(),
					"afterStage", stageName(after), "afterState", after.progressState().name(),
					"result", exception.getMessage(), "explicit", true));
			return new ActionExecutionResult(taskId, action, true, false,
				exception.getMessage(), before, after, authority, null);
		}
	}

	// ==================== Routing（唯一映射：RecoveryActionType -> Existing Authority） ====================

	private String dispatch(String taskId, RecoveryActionType action,
			RecoveryProjection before) {
		return switch (action) {
			case WAIT, REFRESH, VIEW_DETAILS -> noOp(action);
			case RESUME, RETRY_PUSH -> coordinatorRecovery(taskId, RecoveryAction.RETRY_DELIVERY);
			case RETRY_VALIDATION -> coordinatorRecovery(taskId, RecoveryAction.RETRY_VALIDATION);
			case RETRY -> coordinatorRecovery(taskId, RecoveryAction.RETRY_EXECUTION);
			case APPROVE -> approve(before, taskId);
			case REJECT -> reject(before, taskId);
			case APPROVE_PLAN -> approvePlan(taskId);
			case APPROVE_CHANGE -> approveChange(taskId);
			case APPROVE_QUALITY_GATE -> approve(before, taskId);
			case APPROVE_REMOTE_PUSH -> approve(before, taskId);
			case START_REVIEW -> startReview(taskId);
			case PROMOTE -> promote(taskId);
			case CANCEL -> cancel(taskId);
			case RETRY_COMMIT, RETRY_PR, RECHECK_CI, RETRY_PROMOTION, REPLAN -> throw new IllegalStateException(
				"Action " + action + " is not implemented (should have been rejected earlier)");
		};
	}

	/** 只读/no-op 动作：不触发任何状态变更，返回当前投影。 */
	private String noOp(RecoveryActionType action) {
		return "No-op: " + action + " performed (no state mutation)";
	}

	/**
	 * 经 RecoveryCoordinator 显式入口执行（记录 attempt + budget + 并发保护 + audit）。
	 * RETRY_PUSH/RESUME -> RETRY_DELIVERY -> DeliveryPipelineService.resumeFromFailure
	 * -> reconcile -> PUSHING authority -> 新 Remote Push Approval -> WAITING；
	 * 不直接 git push，Coding/Validation/Quality Gate/Commit 均不重跑。
	 */
	private String coordinatorRecovery(String taskId, RecoveryAction recoveryAction) {
		RecoveryAttempt attempt = recoveryCoordinator.executeExplicit(taskId, recoveryAction);
		if (attempt == null) {
			throw new IllegalStateException(
				"Recovery skipped: no active failure or another recovery is already running");
		}
		return attempt.status() == RecoveryAttempt.AttemptStatus.SUCCEEDED
			? "Recovery " + recoveryAction + " succeeded: "
				+ (attempt.failureReason() == null ? "" : attempt.failureReason())
			: "Recovery " + recoveryAction + " failed: "
				+ (attempt.failureReason() == null ? "" : attempt.failureReason());
	}

	/** §六：APPROVE 必须按 currentStage 路由到唯一 authority；无法唯一确定 -> fail-closed。 */
	private String approve(RecoveryProjection before, String taskId) {
		DeliveryPipeline pipeline = deliveryPipelineService.get(taskId);
		return switch (before.currentStage()) {
			case QUALITY_GATE -> {
				String gateId = pipeline == null ? null : pipeline.getQualityGateId();
				if (gateId == null || gateId.isBlank()) {
					throw new IllegalStateException(
						"No quality gate binding for task; approval authority fail-closed");
				}
				qualityGateService.approve(gateId, "USER", "Approved via recovery dispatcher");
				yield "Quality gate approved";
			}
			case REMOTE_PUSH -> {
				String approvalId = pipeline == null ? null : pipeline.getRemotePushApprovalId();
				if (approvalId == null || approvalId.isBlank()) {
					throw new IllegalStateException(
						"No remote push approval binding for task; approval authority fail-closed");
				}
				remotePushApprovalService.approve(approvalId);
				yield "Remote push approval approved";
			}
			case CHANGE -> {
				String changeId = latestChangeId(taskId);
				if (changeId == null) {
					throw new IllegalStateException(
						"No change binding for task; approval authority fail-closed");
				}
				changeService.approve(changeId, "USER");
				yield "Change approved";
			}
			case PLAN_APPROVAL -> approvePlan(taskId);
			default -> throw new IllegalStateException(
				"No approval authority mapped for stage " + before.currentStage()
					+ " (fail-closed)");
		};
	}

	private String reject(RecoveryProjection before, String taskId) {
		DeliveryPipeline pipeline = deliveryPipelineService.get(taskId);
		return switch (before.currentStage()) {
			case QUALITY_GATE -> {
				String gateId = pipeline == null ? null : pipeline.getQualityGateId();
				if (gateId == null || gateId.isBlank()) {
					throw new IllegalStateException(
						"No quality gate binding for task; approval authority fail-closed");
				}
				qualityGateService.reject(gateId, "USER", "Rejected via recovery dispatcher");
				yield "Quality gate rejected";
			}
			case REMOTE_PUSH -> {
				String approvalId = pipeline == null ? null : pipeline.getRemotePushApprovalId();
				if (approvalId == null || approvalId.isBlank()) {
					throw new IllegalStateException(
						"No remote push approval binding for task; approval authority fail-closed");
				}
				remotePushApprovalService.reject(approvalId);
				yield "Remote push approval rejected";
			}
			case CHANGE -> {
				String changeId = latestChangeId(taskId);
				if (changeId == null) {
					throw new IllegalStateException(
						"No change binding for task; approval authority fail-closed");
				}
				changeService.reject(changeId, "USER");
				yield "Change rejected";
			}
			case PLAN_APPROVAL -> {
				String approvalId = taskCenterService.getTask(taskId)
					.map(com.aidevos.orchestrator.taskcenter.TaskRecord::getApprovalId)
					.orElse(null);
				if (approvalId == null || approvalId.isBlank()) {
					throw new IllegalStateException(
						"No plan approval binding for task; approval authority fail-closed");
				}
				planApprovalService.reject(approvalId, "USER", "Rejected via recovery dispatcher");
				yield "Plan rejected";
			}
			default -> throw new IllegalStateException(
				"No approval authority mapped for stage " + before.currentStage()
					+ " (fail-closed)");
		};
	}

	private String approvePlan(String taskId) {
		String approvalId = taskCenterService.getTask(taskId)
			.map(com.aidevos.orchestrator.taskcenter.TaskRecord::getApprovalId)
			.orElse(null);
		if (approvalId == null || approvalId.isBlank()) {
			throw new IllegalStateException(
				"No plan approval binding for task; approval authority fail-closed");
		}
		planApprovalService.approve(approvalId, "USER");
		return "Plan approved";
	}

	private String approveChange(String taskId) {
		String changeId = latestChangeId(taskId);
		if (changeId == null) {
			throw new IllegalStateException(
				"No change binding for task; approval authority fail-closed");
		}
		changeService.approve(changeId, "USER");
		return "Change approved";
	}

	private String startReview(String taskId) {
		String changeId = latestChangeId(taskId);
		if (changeId == null) {
			throw new IllegalStateException(
				"No change binding for task; review authority fail-closed");
		}
		changeService.startReview(changeId);
		return "Change review started";
	}

	private String promote(String taskId) {
		if (promotionService == null) {
			throw new IllegalStateException("No promotion authority available");
		}
		promotionService.promote(taskId);
		return "Execution workspace promotion requested";
	}

	private String latestChangeId(String taskId) {
		DeliveryPipeline pipeline = deliveryPipelineService.get(taskId);
		if (pipeline != null && pipeline.getChangeSetId() != null
				&& !pipeline.getChangeSetId().isBlank()) {
			return pipeline.getChangeSetId();
		}
		java.util.List<ChangeSet> changes = changeService.getChangesByTask(taskId);
		return changes == null || changes.isEmpty() ? null : changes.get(0).getChangeId();
	}

	private String cancel(String taskId) {
		taskCenterService.cancel(taskId);
		return "Task cancelled via TaskCenterService.cancel";
	}

	// ==================== helpers ====================

	private void auditRejected(String taskId, RecoveryActionType action,
			RecoveryProjection before, String authority, String reason) {
		auditService.taskEvent(EventType.RECOVERY_HUMAN_REQUIRED, taskId,
			stageName(before), before.progressState().name(),
			"Recovery action rejected: " + action + " (" + reason + ")",
			Map.of("action", action.name(), "authority", authority,
				"beforeStage", stageName(before), "beforeState", before.progressState().name(),
				"reason", reason, "explicit", true));
	}

	private static AllowedAction find(List<AllowedAction> actions, RecoveryActionType type) {
		if (actions == null) {
			return null;
		}
		return actions.stream()
			.filter(a -> a.action() == type)
			.findFirst().orElse(null);
	}

	private static String stageName(RecoveryProjection projection) {
		Stage stage = projection == null ? null : projection.currentStage();
		return stage == null ? "" : stage.name();
	}
}

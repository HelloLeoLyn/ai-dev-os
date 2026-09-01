package com.aidevos.orchestrator.recovery.projection;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.ChangeStatus;
import com.aidevos.orchestrator.ci.CiRepository;
import com.aidevos.orchestrator.ci.CiRunRecord;
import com.aidevos.orchestrator.ci.CiStatus;
import com.aidevos.orchestrator.commit.CommitRecord;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.commit.CommitStatus;
import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryPipelineService;
import com.aidevos.orchestrator.delivery.DeliveryStatus;
import com.aidevos.orchestrator.diagnosis.FailureCategory;
import com.aidevos.orchestrator.diagnosis.FailureDiagnosis;
import com.aidevos.orchestrator.diagnosis.FailureDiagnosisService;
import com.aidevos.orchestrator.diagnosis.RecommendedAction;
import com.aidevos.orchestrator.execution.ExecutionAttempt;
import com.aidevos.orchestrator.execution.ExecutionAttemptRepository;
import com.aidevos.orchestrator.execution.ExecutionAttemptStatus;
import com.aidevos.orchestrator.execution.query.ExecutionRecordDetail;
import com.aidevos.orchestrator.execution.query.ExecutionRecordQueryService;
import com.aidevos.orchestrator.execution.query.ExecutionRecordSummary;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceReview;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceStatus;
import com.aidevos.orchestrator.approval.ApprovalStatus;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.plan.run.PlanRunStatus;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.pr.PullRequestRecord;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.pr.PullRequestStatus;
import com.aidevos.orchestrator.qualitygate.QualityGateDecision;
import com.aidevos.orchestrator.qualitygate.QualityGateResult;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.recovery.RecoveryAction;
import com.aidevos.orchestrator.recovery.RecoveryAttemptRepository;
import com.aidevos.orchestrator.recovery.RecoveryPolicy;
import com.aidevos.orchestrator.qualitygate.QualityGateStatus;
import com.aidevos.orchestrator.remote.RemoteBranchRecord;
import com.aidevos.orchestrator.remote.RemoteGitService;
import com.aidevos.orchestrator.remote.RemotePushApproval;
import com.aidevos.orchestrator.remote.RemotePushApprovalRepository;
import com.aidevos.orchestrator.remote.RemotePushApprovalStatus;
import com.aidevos.orchestrator.remote.RemoteStatus;
import com.aidevos.orchestrator.taskcenter.ExecutionMode;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.validation.ValidationCheck;
import com.aidevos.orchestrator.validation.ValidationDecision;
import com.aidevos.orchestrator.validation.ValidationRun;
import com.aidevos.orchestrator.validation.ValidationService;
import com.aidevos.orchestrator.validation.ValidationStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * V1-B：Delivery 主链真实状态映射（Projection truth layer）。
 *
 * 与 V1-A 的差异：
 * - 不再只按 DeliveryPipeline.currentStage 判断；每个 Stage 投影都基于真实关联实体
 *   （ChangeSet / ValidationRun / QualityGate / CommitRecord / RemotePushApproval /
 *   RemoteBranchRecord / PullRequestRecord / CiRun）推导
 * - 统一矛盾检测（STATE_CORRUPTION -> BLOCKED，只给 VIEW_DETAILS）
 * - Recovery Point 实体感知：completedStages 只统计已成功实体；willRerunStages 表达
 *   失败点起的后续延续链（§十）
 *
 * 约束：
 * - 只读，不触发任何状态变更
 * - 不根据具体 taskId 特判
 * - 正常等待不是 blocker；elapsed time 不判 FAILED
 * - 未实现动作 implemented=false + enabled=false
 * - 不改任何主状态机；发现缺口只记录（REMAINING GAP）
 */
@Service
public class RecoveryProjectionService {

	private static final String CODE_STATE_INCONSISTENCY = "STATE_INCONSISTENCY";
	private static final String CODE_PUSH_TIMEOUT = "PUSH_TIMEOUT";
	private static final String CODE_PUSH_STALLED = "PUSH_STALLED";
	private static final String CODE_PUSH_REJECTED = "PUSH_REJECTED";
	private static final String CODE_CHANGE_REJECTED = "CHANGE_REJECTED";
	private static final String CODE_QUALITY_GATE_BLOCKED = "QUALITY_GATE_BLOCKED";
	private static final String CODE_VALIDATION_FAILED = "VALIDATION_FAILED";
	private static final String CODE_COMMIT_FAILED = "COMMIT_FAILED";
	private static final String CODE_PR_FAILED = "PULL_REQUEST_FAILED";
	private static final String CODE_CI_FAILED = "CI_FAILED";
	private static final String CODE_DELIVERY_STAGE_FAILED = "DELIVERY_STAGE_FAILED";

	private final TaskCenterService taskCenterService;
	private final DeliveryPipelineService deliveryPipelineService;
	private final FailureDiagnosisService diagnosisService;
	private final PlanRunRepository planRunRepository;
	private final ValidationService validationService;
	private final CiRepository ciRepository;
	private final RemotePushApprovalRepository remotePushApprovalRepository;
	private final ChangeService changeService;
	private final CommitService commitService;
	private final QualityGateService qualityGateService;
	private final PullRequestService pullRequestService;
	private final RemoteGitService remoteGitService;
	private final StageCatalog stageCatalog;
	private final ActionCatalog actionCatalog;
	private final RecoveryPolicy recoveryPolicy;
	private final RecoveryAttemptRepository recoveryAttemptRepository;
	private final ExecutionRecordQueryService executionRecordQueryService;
	private final ExecutionWorkspacePromotionService promotionService;
	private volatile PlanApprovalService planApprovalService;
	private final ExecutionAttemptRepository executionAttemptRepository;
	private final StallPolicy stallPolicy;

	public RecoveryProjectionService(TaskCenterService taskCenterService,
			DeliveryPipelineService deliveryPipelineService,
			FailureDiagnosisService diagnosisService,
			PlanRunRepository planRunRepository,
			ValidationService validationService,
			CiRepository ciRepository,
			RemotePushApprovalRepository remotePushApprovalRepository,
			ChangeService changeService,
			CommitService commitService,
			QualityGateService qualityGateService,
			PullRequestService pullRequestService,
			RemoteGitService remoteGitService,
			StageCatalog stageCatalog,
			ActionCatalog actionCatalog,
			RecoveryPolicy recoveryPolicy,
			RecoveryAttemptRepository recoveryAttemptRepository,
			ExecutionRecordQueryService executionRecordQueryService,
			ExecutionWorkspacePromotionService promotionService,
			ExecutionAttemptRepository executionAttemptRepository,
			StallPolicy stallPolicy) {
		this.taskCenterService = taskCenterService;
		this.deliveryPipelineService = deliveryPipelineService;
		this.diagnosisService = diagnosisService;
		this.planRunRepository = planRunRepository;
		this.validationService = validationService;
		this.ciRepository = ciRepository;
		this.remotePushApprovalRepository = remotePushApprovalRepository;
		this.changeService = changeService;
		this.commitService = commitService;
		this.qualityGateService = qualityGateService;
		this.pullRequestService = pullRequestService;
		this.remoteGitService = remoteGitService;
		this.stageCatalog = stageCatalog;
		this.actionCatalog = actionCatalog;
		this.recoveryPolicy = recoveryPolicy;
		this.recoveryAttemptRepository = recoveryAttemptRepository;
		this.executionRecordQueryService = executionRecordQueryService;
		this.promotionService = promotionService;
		this.executionAttemptRepository = executionAttemptRepository;
		this.stallPolicy = stallPolicy == null ? new StallPolicy() : stallPolicy;
	}

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	public void setPlanApprovalService(PlanApprovalService service) {
		this.planApprovalService = service;
	}

	// ==================== Entry ====================

	public RecoveryProjection getProjection(String taskId) {
		if (taskId == null || taskId.isBlank()) {
			throw new RecoveryProjectionException("TASK_ID_REQUIRED", "taskId is required");
		}
		TaskRecord task = taskCenterService.getTaskReadOnly(taskId).orElse(null);
		if (task == null) {
			throw new RecoveryProjectionException("TASK_NOT_FOUND",
				"No task exists for id: " + taskId);
		}
		DeliveryPipeline pipeline = deliveryPipelineService.get(taskId);
		FailureDiagnosis diagnosis = safeDiagnose(taskId);
		DeliveryEntities entities = pipeline == null ? DeliveryEntities.empty()
			: entities(pipeline);

		// 统一矛盾检测（fail-closed）：有矛盾就不猜恢复动作
		CurrentBlocker corruption = consistencyIssue(task, pipeline, entities);
		if (corruption != null) {
			return corruptProjection(task, pipeline, entities, corruption);
		}

		// 无 pipeline：先跑前半段一致性（§十二），再按终态/前半段投影
		if (pipeline == null) {
			PreDeliverySnapshot snapshot = preDeliverySnapshot(task);
			CurrentBlocker preCorruption = preDeliveryConsistency(task, snapshot);
			if (preCorruption != null) {
				return corruptProjection(task, null, DeliveryEntities.empty(), preCorruption);
			}
			if (isTaskCompleted(task)) {
				return completedProjection(task, null, entities);
			}
			if (isTaskFailedTerminal(task)) {
				return failedTerminalProjection(task, diagnosis);
			}
			return preDeliveryProjection(task, snapshot);
		}

		// pipeline 存在：终态优先
		if (isTaskCompleted(task)) {
			return mergeDeliveryFacts(task, pipeline, completedProjection(task, pipeline, entities));
		}
		if (isTaskFailedTerminal(task)) {
			if (pipeline.getStatus() == DeliveryStatus.FAILED) {
				return mergeDeliveryFacts(task, pipeline, failedProjection(task, pipeline, diagnosis, entities));
			}
			return failedTerminalProjection(task, diagnosis);
		}
		if (pipeline.getStatus() == DeliveryStatus.COMPLETE) {
			return mergeDeliveryFacts(task, pipeline, completedProjection(task, pipeline, entities));
		}
		if (pipeline.getStatus() == DeliveryStatus.FAILED) {
			return mergeDeliveryFacts(task, pipeline, failedProjection(task, pipeline, diagnosis, entities));
		}
		// RUNNING / WAITING_APPROVAL：按真实实体推导 stage 并投影
		Stage stage = deriveStage(pipeline, entities);
		return mergeDeliveryFacts(task, pipeline,
			stageProjection(task, pipeline, entities, stage, diagnosis));
	}

	private RecoveryProjection mergeDeliveryFacts(TaskRecord task, DeliveryPipeline pipeline,
			RecoveryProjection projection) {
		List<Stage> completed = new ArrayList<>(frontCompletedStages(preDeliverySnapshot(task)));
		DeliveryEntities entities = entities(pipeline);
		if (entities.commit != null && entities.commit.getStatus() == CommitStatus.SUCCESS
				&& !completed.contains(Stage.PROMOTION)) {
			completed.add(Stage.PROMOTION);
		}
		for (Stage stage : projection.recoveryPoint().completedStages()) {
			if (!completed.contains(stage)) completed.add(stage);
		}
		List<Stage> skipped = pipeline.getSkippedStages().stream()
			.map(stageCatalog::fromDeliveryStage).filter(java.util.Objects::nonNull)
			.distinct().toList();
		RecoveryPoint point = new RecoveryPoint(projection.recoveryPoint().stage(),
			projection.recoveryPoint().resumeFrom(), completed,
			projection.recoveryPoint().willRerunStages(), skipped);
		return new RecoveryProjection(projection.taskId(), projection.currentStage(),
			projection.progressState(), projection.blocker(), projection.allowedActions(),
			projection.progressEvidence(), point, projection.generatedAt());
	}

	// ==================== Consistency（§十二） ====================

	/** 返回 null 表示一致；返回 blocker 表示 STATE_CORRUPTION（fail-closed）。 */
	private CurrentBlocker consistencyIssue(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		if (pipeline == null) {
			return null;
		}
		// 1. task 终态与 delivery 终态冲突
		boolean taskCompleted = isTaskCompleted(task);
		boolean taskFailed = isTaskFailedTerminal(task);
		if (taskCompleted && pipeline.getStatus() == DeliveryStatus.FAILED) {
			return corruption("task=" + task.getStatus()
				+ " vs pipeline=" + pipeline.getStatus());
		}
		if (taskFailed && pipeline.getStatus() == DeliveryStatus.COMPLETE) {
			return corruption("task=" + task.getStatus()
				+ " vs pipeline=" + pipeline.getStatus());
		}
		// 2. pipeline COMPLETE 但关键实体 FAILED -> 不能假装 COMPLETE
		if (pipeline.getStatus() == DeliveryStatus.COMPLETE) {
			if (e.ciRun != null && e.ciRun.getStatus() == CiStatus.FAILED) {
				return corruption("pipeline=COMPLETE but ciRun=FAILED");
			}
			if (e.commit != null && e.commit.getStatus() == CommitStatus.FAILED) {
				return corruption("pipeline=COMPLETE but commit=FAILED");
			}
			if (e.push != null && e.push.getStatus() == RemoteStatus.FAILED) {
				return corruption("pipeline=COMPLETE but push=FAILED");
			}
			if (e.validation != null && e.validation.getStatus() == ValidationStatus.FAILED) {
				return corruption("pipeline=COMPLETE but validation=FAILED");
			}
			if (e.pullRequest != null && e.pullRequest.getStatus() == PullRequestStatus.FAILED) {
				return corruption("pipeline=COMPLETE but pullRequest=FAILED");
			}
		}
		// 3. CI run 已绑定但 pipeline 无 PR 绑定
		if (e.ciRun != null && isBlank(pipeline.getPullRequestId())) {
			return corruption("ciRun bound but pipeline.pullRequestId is empty");
		}
		// 4. approval=CONSUMED 但 commitId 不匹配
		if (e.approval != null && e.approval.getStatus() == RemotePushApprovalStatus.CONSUMED
				&& !isBlank(pipeline.getCommitId())
				&& !isBlank(e.approval.getCommitId())
				&& !pipeline.getCommitId().equals(e.approval.getCommitId())) {
			return corruption("approval=CONSUMED for commit=" + e.approval.getCommitId()
				+ " but pipeline.commitId=" + pipeline.getCommitId());
		}
		// 5. change.workspaceId != pipeline.executionWorkspaceId
		if (e.change != null && !isBlank(e.change.getWorkspaceId())
				&& !isBlank(pipeline.getExecutionWorkspaceId())
				&& !pipeline.getExecutionWorkspaceId().equals(e.change.getWorkspaceId())) {
			return corruption("change.workspaceId=" + e.change.getWorkspaceId()
				+ " but pipeline.executionWorkspaceId="
				+ pipeline.getExecutionWorkspaceId());
		}
		// 6. Validation retry 新 run 与 pipeline binding 不一致（run 的 changeSetId != pipeline.changeSetId）
		if (e.validation != null && !isBlank(e.validation.getChangeSetId())
				&& !isBlank(pipeline.getChangeSetId())
				&& !pipeline.getChangeSetId().equals(e.validation.getChangeSetId())) {
			return corruption("validationRun.changeSetId=" + e.validation.getChangeSetId()
				+ " but pipeline.changeSetId=" + pipeline.getChangeSetId());
		}
		// 7. entity RUNNING 但 finishedAt/completedAt 已存在（数据矛盾，不是 stall）
		if (e.ciRun != null && e.ciRun.getStatus() == CiStatus.RUNNING
				&& e.ciRun.getFinishedAt() != null) {
			return corruption("ciRun=RUNNING but finishedAt=" + e.ciRun.getFinishedAt());
		}
		if (e.validation != null && e.validation.getStatus() == ValidationStatus.RUNNING
				&& e.validation.getCompletedAt() != null) {
			return corruption("validation=RUNNING but completedAt="
				+ e.validation.getCompletedAt());
		}
		// 8. SUCCESS 但失败证据明确冲突
		if (e.validation != null && e.validation.getStatus() == ValidationStatus.SUCCESS
				&& (e.validation.getDecision() == ValidationDecision.FAIL
					|| e.validation.getDecision() == ValidationDecision.BLOCK)) {
			return corruption("validation=SUCCESS but decision="
				+ e.validation.getDecision());
		}
		return null;
	}

	private CurrentBlocker corruption(String detail) {
		return new CurrentBlocker(CODE_STATE_INCONSISTENCY, FailureCategory.UNKNOWN,
			"Conflicting state: task and delivery entities disagree",
			detail, Stage.CHANGE, DeliveryFailureClass.FATAL, false);
	}

	/** fail-closed：矛盾 -> BLOCKED，只给 VIEW_DETAILS，禁止 resolver 猜着继续。 */
	private RecoveryProjection corruptProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities entities, CurrentBlocker blocker) {
		Stage stage = pipeline == null ? Stage.CHANGE : deriveStage(pipeline, entities);
		// WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1：STATE_INCONSISTENCY 时
		// 只允许只读探查（VIEW_DETAILS/REFRESH）与人工取消（CANCEL），禁止自动继续。
		List<AllowedAction> actions = List.of(
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Read-only details remain available while the inconsistency is investigated"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
		return RecoveryProjection.of(task.getTaskId(), stage, ProgressState.BLOCKED,
			blocker, actions, evidence(task, pipeline, entities, blocker, null),
			new RecoveryPoint(stage, null, completedStages(entities), List.of()));
	}

	// ==================== Completed / Terminal ====================

	private RecoveryProjection completedProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities entities) {
		// Timeline 事实一致性：completedStages 只能包含真实发生/成功的实体。
		// 前置阶段（planRun/workspace/execution/review/change）来自 PreDeliverySnapshot 事实；
		// delivery 阶段来自成功实体（completedStages(entities)）。
		// 不允许根据 Task SUCCESS 推断后续阶段全部 completed。
		List<Stage> completed = new ArrayList<>();
		for (Stage stage : frontCompletedStages(preDeliverySnapshot(task))) {
			if (!completed.contains(stage)) {
				completed.add(stage);
			}
		}
		for (Stage stage : completedStages(entities)) {
			if (!completed.contains(stage)) {
				completed.add(stage);
			}
		}
		return RecoveryProjection.of(task.getTaskId(), Stage.COMPLETE,
			ProgressState.COMPLETED, null, List.of(),
			evidence(task, pipeline, entities, null, "COMPLETED"),
			new RecoveryPoint(Stage.COMPLETE, null, completed, List.of()));
	}

	private RecoveryProjection failedTerminalProjection(TaskRecord task,
			FailureDiagnosis diagnosis) {
		// FAILURE-DIAGNOSTICS-V1：stage 从诊断推导（Code Generation→CODE_GENERATION 等），
		// 不再硬编码 EXECUTION——主流程 Blocker 直接显示准确失败阶段。
		Stage stage = stageFromDiagnosis(diagnosis);
		CurrentBlocker blocker = diagnosis == null
			? new CurrentBlocker("TASK_FAILED", FailureCategory.UNKNOWN,
				"Task failed without an active delivery pipeline",
				task.getErrorMessage() == null ? "" : task.getErrorMessage(),
				stage, DeliveryFailureClass.HUMAN_REQUIRED, false)
			: blockerFrom(diagnosis, stage, DeliveryFailureClass.HUMAN_REQUIRED);
		return RecoveryProjection.of(task.getTaskId(), stage, ProgressState.FAILED_TERMINAL,
			blocker, terminalActions(task, stage),
			evidence(task, null, DeliveryEntities.empty(), blocker, null),
			new RecoveryPoint(stage, null, List.of(), List.of()));
	}

	/**
	 * FAILURE-DIAGNOSTICS-V1：把诊断 stage 文本映射到统一 Stage 枚举。
	 * 规则诊断 stage（如 "Code Generation" / "Workspace Preparation" / "Patch Apply"）
	 * 映射到对应阶段；未知/空回退 EXECUTION。
	 */
	private Stage stageFromDiagnosis(FailureDiagnosis diagnosis) {
		if (diagnosis == null || diagnosis.stage() == null) {
			return Stage.EXECUTION;
		}
		String s = diagnosis.stage().toLowerCase();
		if (s.contains("workspace")) {
			return Stage.WORKSPACE_PREPARATION;
		}
		if (s.contains("code generation")) {
			return Stage.CODE_GENERATION;
		}
		if (s.contains("review")) {
			return Stage.REVIEW;
		}
		if (s.contains("promot")) {
			return Stage.PROMOTION;
		}
		if (s.contains("change")) {
			return Stage.CHANGE;
		}
		if (s.contains("validat")) {
			return Stage.VALIDATION;
		}
		if (s.contains("quality gate")) {
			return Stage.QUALITY_GATE;
		}
		if (s.contains("commit")) {
			return Stage.COMMIT;
		}
		if (s.contains("push")) {
			return Stage.REMOTE_PUSH;
		}
		if (s.contains("pull request")) {
			return Stage.PULL_REQUEST;
		}
		if (s.contains("ci")) {
			return Stage.CI;
		}
		// Execution/Maven / Patch Apply / Model Resolution / 未知阶段 → EXECUTION
		return Stage.EXECUTION;
	}

	// ==================== FAILED pipeline ====================

	private RecoveryProjection failedProjection(TaskRecord task, DeliveryPipeline pipeline,
			FailureDiagnosis diagnosis, DeliveryEntities e) {
		Stage stage = deriveFailedStage(pipeline, e, diagnosis);
		DeliveryFailureClass failureClass = pipeline.getFailureClass() == null
			? (diagnosis != null && diagnosis.retryable() ? DeliveryFailureClass.RECOVERABLE
				: DeliveryFailureClass.HUMAN_REQUIRED)
			: pipeline.getFailureClass();

		// 特例：CHANGE REJECTED / QUALITY GATE BLOCK -> BLOCKED（不是可自动恢复失败）
		if (stage == Stage.CHANGE && e.change != null
				&& e.change.getStatus() == ChangeStatus.REJECTED) {
			return blockedProjection(task, pipeline, e,
				new CurrentBlocker(CODE_CHANGE_REJECTED, FailureCategory.UNKNOWN,
					"Change set was rejected", "change=" + e.change.getChangeId(),
					stage, DeliveryFailureClass.HUMAN_REQUIRED, false));
		}
		if (stage == Stage.QUALITY_GATE && e.gate != null
				&& e.gate.getDecision() == QualityGateDecision.BLOCK) {
			return blockedProjection(task, pipeline, e,
				new CurrentBlocker(CODE_QUALITY_GATE_BLOCKED, FailureCategory.UNKNOWN,
					"Quality gate blocked the delivery", "gate=" + e.gate.getGateResultId(),
					stage, DeliveryFailureClass.HUMAN_REQUIRED, false));
		}

		boolean terminal = failureClass == DeliveryFailureClass.HUMAN_REQUIRED
			|| failureClass == DeliveryFailureClass.FATAL;
		CurrentBlocker blocker = stageBlocker(stage, diagnosis, failureClass, e, pipeline);
		ProgressState state = terminal ? ProgressState.FAILED_TERMINAL
			: ProgressState.FAILED_RECOVERABLE;
		List<AllowedAction> actions = failedActions(task, stage, state, failureClass,
			diagnosis, e);
		// V1-C §九：recovery attempt budget 接线——预算耗尽则禁用主恢复动作
		Budget budget = budgetFor(task, diagnosis, actions);
		actions = applyBudget(actions, budget);
		RecoveryPoint point = failureRecoveryPoint(stage, state, e);
		return RecoveryProjection.of(task.getTaskId(), stage, state, blocker, actions,
			evidence(task, pipeline, e, blocker,
				stage == Stage.REMOTE_PUSH ? "PUSHING" : null,
				budget.attempt(), budget.maxAttempts()),
			point);
	}

	private RecoveryProjection blockedProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker) {
		List<AllowedAction> actions = List.of(
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Inspect why the delivery is blocked"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
		return RecoveryProjection.of(task.getTaskId(), blocker.sourceStage(),
			ProgressState.BLOCKED, blocker, actions,
			evidence(task, pipeline, e, blocker, null),
			new RecoveryPoint(blocker.sourceStage(), null, completedStages(e), List.of()));
	}

	/** 每个 Stage 的失败 blocker：优先 diagnosis，Validation 用结构化 check 证据。 */
	private CurrentBlocker stageBlocker(Stage stage, FailureDiagnosis diagnosis,
			DeliveryFailureClass failureClass, DeliveryEntities e, DeliveryPipeline pipeline) {
		if (stage == Stage.VALIDATION && e.validation != null) {
			CurrentBlocker structured = validationBlocker(e.validation, failureClass);
			if (structured != null) {
				return structured;
			}
		}
		if (diagnosis != null) {
			return blockerFrom(diagnosis, stage, failureClass);
		}
		// 兜底：基于真实实体状态的 blocker（不简化为裸 DELIVERY_FAILED）
		return switch (stage) {
			case REMOTE_PUSH -> new CurrentBlocker(
				isPushTimeout(pipeline) ? CODE_PUSH_TIMEOUT : CODE_DELIVERY_STAGE_FAILED,
				FailureCategory.DELIVERY,
				isPushTimeout(pipeline) ? "Git push timed out (transient)"
					: "Remote push failed",
				pipeline.getFailureReason() == null ? "" : pipeline.getFailureReason(),
				stage, failureClass,
				failureClass == DeliveryFailureClass.RECOVERABLE
					|| failureClass == DeliveryFailureClass.TRANSIENT);
			case COMMIT -> new CurrentBlocker(CODE_COMMIT_FAILED,
				FailureCategory.DELIVERY, "Git commit failed",
				pipeline.getFailureReason() == null ? "" : pipeline.getFailureReason(),
				stage, failureClass,
				failureClass == DeliveryFailureClass.RECOVERABLE);
			case PULL_REQUEST -> new CurrentBlocker(CODE_PR_FAILED,
				FailureCategory.DELIVERY, "Pull request creation failed",
				"pullRequestStatus=" + (e.pullRequest == null ? "null" : e.pullRequest.getStatus())
					+ (e.pullRequest != null && !isBlank(e.pullRequest.getUrl()) ? " url=" + e.pullRequest.getUrl() : ""),
				stage, failureClass,
				failureClass == DeliveryFailureClass.RECOVERABLE);
			case CI -> new CurrentBlocker(CODE_CI_FAILED, FailureCategory.DELIVERY,
				"CI check failed",
				"ciRun=" + (e.ciRun == null ? "null" : e.ciRun.getCiRunId()),
				stage, failureClass,
				failureClass == DeliveryFailureClass.RECOVERABLE);
			default -> blockerFrom(diagnosis, stage, failureClass);
		};
	}

	private CurrentBlocker blockerFrom(FailureDiagnosis diagnosis, Stage stage,
			DeliveryFailureClass failureClass) {
		// FAILURE-DIAGNOSTICS-V1：透传原始错误码 + 确定性恢复动作 + 失败时间。
		return new CurrentBlocker(diagnosis.code(), diagnosis.category(),
			diagnosis.summary(), diagnosis.rootCause(), stage, failureClass,
			diagnosis.retryable(), diagnosis.errorCode(),
			recoveryActionText(diagnosis), null,
			diagnosis.exceptionType(), diagnosis.rootCause());
	}

	/**
	 * FAILURE-DIAGNOSTICS-V1：按错误类型给出确定性处理建议；无安全恢复动作时才落“人工介入”。
	 */
	private String recoveryActionText(FailureDiagnosis diagnosis) {
		if (diagnosis == null) {
			return "人工介入：检查任务详情与执行记录。";
		}
		String errorCode = diagnosis.errorCode() == null ? "" : diagnosis.errorCode();
		String code = diagnosis.code() == null ? "" : diagnosis.code();
		String combined = (errorCode + " " + code).toLowerCase();
		if (combined.contains("workspace")
				|| combined.contains("worktree")
				|| combined.contains("execution workspace required")) {
			if (combined.contains("trust")) {
				return "检查 trusted 配置：确认 source workspace 在 config.toml 中已 trusted，然后重新准备 Workspace。";
			}
			return "重新准备隔离 Workspace：确认 source workspace 是 git 仓库且 HEAD 存在，检查 Git worktree 原始错误后重试。";
		}
		if (combined.contains("postgres") || combined.contains("database")) {
			return "检查 PostgreSQL：确认 ai-dev-os-postgres 容器运行且 ai_dev_os 库可连接（docker compose ps / health）。";
		}
		if (combined.contains("invalid_code_change_proposal")
				|| combined.contains("invalid code change proposal")) {
			return "模型输出的 CodeChangeProposal 无法解析：查看 Root Cause 中的解析错误与原始输出，让模型按 schema 重新输出（oldText 必须逐字复制自输入）。";
		}
		if (combined.contains("patch_apply_failed") || combined.contains("patch apply")) {
			return "确定性 patch.apply 失败：查看 Root Cause 中的具体文件与 oldText 匹配情况（不存在/不唯一/编码），修订 Proposal 后重试。";
		}
		// STRUCTURED-GENERATION-HTTP-PROXY-V1：无工具结构化生成网络/代理失败 → 精确动作。
		if (combined.contains("structured_generation_failed")
				&& (combined.contains("timeout") || combined.contains("connect")
					|| combined.contains("network") || combined.contains("proxy"))) {
			return "检查模型网络/代理后重试：确认模型 Provider 可达，代理配置（HTTP_PROXY/HTTPS_PROXY 或应用代理设置）正确后重试。";
		}
		// STRUCTURED-GENERATION-CREDENTIAL-CLOSED-LOOP-V1：Provider 认证失败 → 检查凭据引用。
		if (combined.contains("provider_authentication_failed")
				|| combined.contains("authentication failed")
				|| combined.contains("authentication fails")
				|| combined.contains("invalid api key")
				|| combined.contains("invalid token")
				|| combined.contains("invalid credential")) {
			return "检查 Provider 凭据引用：确认 ProviderDefinition.credentialRef 指向的凭据（环境变量/密钥）存在且有效，401/403 通常为密钥无效、过期或未配置，修正后重试。";
		}
		if (combined.contains("timeout") || combined.contains("network")) {
			return "网络/超时类失败：检查网络连通性后重试（如 git push、provider 请求）。";
		}
		if (combined.contains("model") || combined.contains("provider")) {
			return "模型/Provider 问题：检查模型配置、凭据与配额后重试或换模型。";
		}
		return switch (diagnosis.recommendedAction() == null ? RecommendedAction.HUMAN_INTERVENTION
			: diagnosis.recommendedAction()) {
			case RETRY -> "可直接重试（瞬时/可恢复失败）。";
			case REPLAN -> "重新规划（REPLAN）：修订目标后重新生成 Plan。";
			case FIX_CONFIGURATION -> "修复配置后重试（详见 Root Cause）。";
			case RETRY_DELIVERY -> "重试 Delivery（推送/交付阶段可恢复失败）。";
			case CHECK_NETWORK_RETRY -> "检查模型网络/代理后重试：确认模型 Provider 可达，代理配置（HTTP_PROXY/HTTPS_PROXY 或应用代理设置）正确后重试。";
			case NONE -> "无需处理。";
			case HUMAN_INTERVENTION -> "人工介入：检查 Root Cause 与执行记录，确认具体处理方式。";
		};
	}

	// ==================== Stage projection（pipeline RUNNING / WAITING_APPROVAL） ====================

	private RecoveryProjection stageProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, Stage stage, FailureDiagnosis diagnosis) {
		return switch (stage) {
			case CHANGE -> changeProjection(task, pipeline, e);
			case VALIDATION -> validationProjection(task, pipeline, e);
			case QUALITY_GATE -> qualityGateProjection(task, pipeline, e);
			case COMMIT -> commitProjection(task, pipeline, e);
			case REMOTE_PUSH -> remotePushProjection(task, pipeline, e, diagnosis,
				Instant.now());
			case PULL_REQUEST -> pullRequestProjection(task, pipeline, e);
			case CI -> ciProjection(task, pipeline, e);
			default -> RecoveryProjection.of(task.getTaskId(), stage,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, pipeline, e, null, stage.name()),
				new RecoveryPoint(stage, stage, completedStages(e), List.of()));
		};
	}

	// ---- CHANGE（§二） ----

	private RecoveryProjection changeProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		ChangeSet change = e.change;
		if (change == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null, "CHANGE_PENDING"),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, completedStages(e), List.of()));
		}
		return switch (change.getStatus()) {
			case CREATED -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_HUMAN, null, changeStartReviewActions(),
				evidence(task, pipeline, e, null,
					"CHANGE_" + change.getStatus()),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, completedStages(e), List.of()));
			case REVIEWING -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_HUMAN, null, changeApproveActions(),
				evidence(task, pipeline, e, null,
					"CHANGE_" + change.getStatus()),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, completedStages(e), List.of()));
			case APPROVED, COMMITTED -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"CHANGE_" + change.getStatus()),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, completedStages(e), List.of()));
			case REJECTED -> blockedProjection(task, pipeline, e,
				new CurrentBlocker(CODE_CHANGE_REJECTED, FailureCategory.UNKNOWN,
					"Change set was rejected", "change=" + change.getChangeId(),
					Stage.CHANGE, DeliveryFailureClass.HUMAN_REQUIRED, false));
		};
	}

	/** CREATED：先启动评审（ChangeService.startReview 已接通）。 */
	private List<AllowedAction> changeStartReviewActions() {
		return List.of(
			action(RecoveryActionType.START_REVIEW, true,
				"Start the change review"),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Review the change diff before deciding"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	/** REVIEWING：审批 Change（与 Review/Promotion 概念分离）。 */
	private List<AllowedAction> changeApproveActions() {
		return List.of(
			action(RecoveryActionType.APPROVE_CHANGE, true,
				"Approve the change set to continue delivery"),
			action(RecoveryActionType.REJECT, true, "Reject the change set"),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Review the change diff before deciding"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ---- VALIDATION（§三） ----

	private RecoveryProjection validationProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		ValidationRun run = e.validation;
		if (run == null || run.getStatus() == ValidationStatus.PENDING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.VALIDATION,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					run == null ? "VALIDATION_NOT_STARTED" : "VALIDATION_PENDING"),
				new RecoveryPoint(Stage.VALIDATION, Stage.VALIDATION,
					completedStages(e), List.of()));
		}
		if (run.getStatus() == ValidationStatus.RUNNING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.VALIDATION,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"VALIDATION_RUNNING"),
				new RecoveryPoint(Stage.VALIDATION, Stage.VALIDATION,
					completedStages(e), List.of()));
		}
		if (run.getStatus() == ValidationStatus.SUCCESS
				|| run.getStatus() == ValidationStatus.SKIPPED) {
			return RecoveryProjection.of(task.getTaskId(), Stage.VALIDATION,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"VALIDATION_" + run.getStatus()),
				new RecoveryPoint(Stage.VALIDATION, null, completedStages(e), List.of()));
		}
		// FAILED / ERROR / BLOCKED（pipeline 尚未 FAILED 的瞬态）
		CurrentBlocker blocker = validationBlocker(run, DeliveryFailureClass.RECOVERABLE);
		if (blocker == null) {
			blocker = new CurrentBlocker(CODE_VALIDATION_FAILED, FailureCategory.VALIDATION,
				"Delivery validation failed",
				run.getSummary() == null ? "" : run.getSummary(),
				Stage.VALIDATION, DeliveryFailureClass.RECOVERABLE, true);
		}
		return RecoveryProjection.of(task.getTaskId(), Stage.VALIDATION,
			ProgressState.FAILED_RECOVERABLE, blocker,
			List.of(
				action(RecoveryActionType.VIEW_DETAILS, true,
					"Inspect the failed validation checks"),
				action(RecoveryActionType.RETRY_VALIDATION, true,
					"Retry validation; change set and workspace are reused"),
				action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
				action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)")),
			evidence(task, pipeline, e, blocker, "VALIDATION_FAILED"),
			new RecoveryPoint(Stage.VALIDATION, Stage.VALIDATION, completedStages(e),
				continuation(Stage.VALIDATION)));
	}

	/** 结构化 Validation blocker：failed check / errorCode / selectedTest / exitCode / workingDirectory。 */
	private CurrentBlocker validationBlocker(ValidationRun run,
			DeliveryFailureClass failureClass) {
		if (run == null || run.getChecks() == null) {
			return null;
		}
		for (ValidationCheck check : run.getChecks()) {
			if (check.getStatus() != ValidationStatus.FAILED) {
				continue;
			}
			String errorCode = metadata(check, "errorCode");
			String selectedTest = metadata(check, "selectedTest");
			String exitCode = metadata(check, "exitCode");
			String workingDirectory = metadata(check, "workingDirectory");
			StringBuilder detail = new StringBuilder("failedCheck=" + check.getName());
			if (!isBlank(errorCode)) {
				detail.append(" errorCode=").append(errorCode);
			}
			if (!isBlank(selectedTest)) {
				detail.append(" selectedTest=").append(selectedTest);
			}
			if (!isBlank(exitCode)) {
				detail.append(" exitCode=").append(exitCode);
			}
			if (!isBlank(workingDirectory)) {
				detail.append(" workingDirectory=").append(workingDirectory);
			}
			if (!isBlank(check.getErrorMessage())) {
				detail.append(" message=").append(check.getErrorMessage());
			}
			return new CurrentBlocker(CODE_VALIDATION_FAILED, FailureCategory.VALIDATION,
				"Validation failed: " + check.getName(), detail.toString(),
				Stage.VALIDATION, failureClass, true);
		}
		return null;
	}

	private String metadata(ValidationCheck check, String key) {
		Object value = check.getMetadata() == null ? null : check.getMetadata().get(key);
		return value == null ? "" : String.valueOf(value);
	}

	// ---- QUALITY GATE（§四） ----

	private RecoveryProjection qualityGateProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		QualityGateResult gate = e.gate;
		if (gate == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.QUALITY_GATE,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"QUALITY_GATE_EVALUATING"),
				new RecoveryPoint(Stage.QUALITY_GATE, Stage.QUALITY_GATE,
					completedStages(e), List.of()));
		}
		return switch (gate.getDecision()) {
			case PASS -> RecoveryProjection.of(task.getTaskId(), Stage.QUALITY_GATE,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"QUALITY_GATE_PASS"),
				new RecoveryPoint(Stage.QUALITY_GATE, null, completedStages(e), List.of()));
			case REQUIRE_APPROVAL -> RecoveryProjection.of(task.getTaskId(),
				Stage.QUALITY_GATE, ProgressState.WAITING_HUMAN, null,
				gateDecisionActions(),
				evidence(task, pipeline, e, null, "QUALITY_GATE_WAITING_APPROVAL"),
				new RecoveryPoint(Stage.QUALITY_GATE, Stage.QUALITY_GATE,
					completedStages(e), List.of()));
			case BLOCK -> blockedProjection(task, pipeline, e,
				new CurrentBlocker(CODE_QUALITY_GATE_BLOCKED, FailureCategory.UNKNOWN,
					"Quality gate blocked the delivery",
					"gate=" + gate.getGateResultId(), Stage.QUALITY_GATE,
					DeliveryFailureClass.HUMAN_REQUIRED, false));
		};
	}

	/** Quality gate 人工决策：APPROVE_QUALITY_GATE/REJECT 必须明确 requiresApproval=true（§四）。 */
	private List<AllowedAction> gateDecisionActions() {
		return List.of(
			action(RecoveryActionType.APPROVE_QUALITY_GATE, true,
				"Quality gate requires explicit approval to continue", true),
			action(RecoveryActionType.REJECT, true,
				"Quality gate requires explicit approval decision", true),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Review gate reasons and validation summary"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ---- COMMIT（§五） ----

	private RecoveryProjection commitProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		CommitRecord commit = e.commit;
		if (commit == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.COMMIT,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"COMMIT_NOT_STARTED"),
				new RecoveryPoint(Stage.COMMIT, Stage.COMMIT, completedStages(e), List.of()));
		}
		return switch (commit.getStatus()) {
			case PENDING, COMMITTING -> RecoveryProjection.of(task.getTaskId(), Stage.COMMIT,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"COMMIT_" + commit.getStatus()),
				new RecoveryPoint(Stage.COMMIT, Stage.COMMIT, completedStages(e), List.of()));
			case SUCCESS -> RecoveryProjection.of(task.getTaskId(), Stage.COMMIT,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null, "COMMIT_SUCCESS"),
				// 已成功 commit：不会重跑（completedStages 含 COMMIT）
				new RecoveryPoint(Stage.COMMIT, null, completedStages(e), List.of()));
			case FAILED -> {
				CurrentBlocker blocker = new CurrentBlocker(CODE_COMMIT_FAILED,
					FailureCategory.DELIVERY, "Git commit failed",
					"commit=" + commit.getCommitId()
						+ (pipeline.getFailureReason() == null ? ""
							: " reason=" + pipeline.getFailureReason()),
					Stage.COMMIT, DeliveryFailureClass.RECOVERABLE, true);
				yield RecoveryProjection.of(task.getTaskId(), Stage.COMMIT,
					ProgressState.FAILED_RECOVERABLE, blocker,
					List.of(
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect the commit failure"),
						action(RecoveryActionType.RETRY_COMMIT, false,
							"RETRY_COMMIT not implemented in V1-B (use RESUME)"),
						action(RecoveryActionType.RESUME, true,
							"Resume delivery from the commit stage"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, pipeline, e, blocker, "COMMIT_FAILED"),
					new RecoveryPoint(Stage.COMMIT, Stage.COMMIT, completedStages(e),
						continuation(Stage.COMMIT)));
			}
		};
	}

	// ---- REMOTE PUSH（§六，本轮重点） ----

	private RecoveryProjection remotePushProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, FailureDiagnosis diagnosis, Instant now) {
		// G/F：push 已失败（pipeline 尚未 FAILED 的瞬态）
		if (e.push != null && e.push.getStatus() == RemoteStatus.FAILED) {
			boolean timeout = isPushTimeout(pipeline)
				|| (diagnosis != null && CODE_PUSH_TIMEOUT.equals(diagnosis.code()));
			boolean terminal = !timeout && (diagnosis == null || !diagnosis.retryable());
			CurrentBlocker blocker = new CurrentBlocker(
				timeout ? CODE_PUSH_TIMEOUT : CODE_DELIVERY_STAGE_FAILED,
				FailureCategory.DELIVERY,
				timeout ? "Git push timed out (transient delivery/network failure)"
					: "Remote push failed (non-transient)",
				pipeline.getFailureReason() == null ? "" : pipeline.getFailureReason(),
				Stage.REMOTE_PUSH,
				terminal ? DeliveryFailureClass.HUMAN_REQUIRED
					: DeliveryFailureClass.RECOVERABLE,
				!terminal);
			ProgressState state = terminal ? ProgressState.FAILED_TERMINAL
				: ProgressState.FAILED_RECOVERABLE;
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH, state,
				blocker,
				List.of(
					action(RecoveryActionType.VIEW_DETAILS, true,
						"Inspect the push failure evidence"),
					action(RecoveryActionType.RETRY_PUSH, !terminal,
						timeout
							? "Retry the remote push; commit/validation/change are reused"
							: "Non-transient push failure — do not auto-retry"),
					action(RecoveryActionType.RESUME, !terminal,
						"Resume delivery from the push stage"),
					action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
					action(RecoveryActionType.CANCEL, true,
						"Cancel the task (destructive)")),
				evidence(task, pipeline, e, blocker, "PUSH_FAILED"),
				new RecoveryPoint(Stage.REMOTE_PUSH,
					terminal ? null : Stage.REMOTE_PUSH, completedStages(e),
					terminal ? List.of() : continuation(Stage.REMOTE_PUSH)));
		}
		// A：approval=PENDING -> WAITING_HUMAN
		if (e.approval != null && e.approval.getStatus() == RemotePushApprovalStatus.PENDING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
				ProgressState.WAITING_HUMAN, null,
				pushApprovalActions(), evidence(task, pipeline, e, null,
					"REMOTE_PUSH_APPROVAL_PENDING"),
				new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
					completedStages(e), List.of()));
		}
		// B：approval=APPROVED + push 未开始 -> WAITING_SYSTEM（push authority 即将执行）
		if (e.approval != null && e.approval.getStatus() == RemotePushApprovalStatus.APPROVED
				&& (e.push == null || e.push.getStatus() == RemoteStatus.PENDING)) {
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null, "PUSH_APPROVED"),
				new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
					completedStages(e), List.of()));
		}
		// D/E：push 在途（PUSHING）——真实 progress 信号 = RemoteBranchRecord.updatedAt（实体状态迁移）
		if (e.push != null && e.push.getStatus() == RemoteStatus.PUSHING) {
			Instant lastProgress = e.push.getUpdatedAt();
			ProgressState state = interpretStall(Stage.REMOTE_PUSH, lastProgress, now,
				ProgressSource.ENTITY_UPDATE);
			if (state == ProgressState.SUSPECTED_STALL) {
				// E：超过 soft threshold 且无 progress -> 仅 SUSPECTED_STALL（可能慢≠挂），不直接 FAILED
				CurrentBlocker blocker = new CurrentBlocker(CODE_PUSH_STALLED,
					FailureCategory.DELIVERY,
					"Push has been in flight without progress for over "
						+ stallPolicy.softStall(Stage.REMOTE_PUSH).toSeconds() + "s",
					"RemoteBranchRecord=PUSHING lastProgress=" + lastProgress
						+ " softThreshold=" + stallPolicy.softStall(Stage.REMOTE_PUSH),
					Stage.REMOTE_PUSH, DeliveryFailureClass.TRANSIENT, true);
				return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
					ProgressState.SUSPECTED_STALL, blocker,
					stallActions(), evidence(task, pipeline, e, blocker, "PUSHING",
						0, 0, null, ProgressSource.ENTITY_UPDATE),
					new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
						completedStages(e), stageList(Stage.REMOTE_PUSH)));
			}
			// D：在途且未过 soft threshold -> RUNNING + WAIT（不是失败）
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
				ProgressState.RUNNING, null,
				pushInFlightActions(), evidence(task, pipeline, e, null, "PUSHING",
					0, 0, null, ProgressSource.ENTITY_UPDATE),
				new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
					completedStages(e), List.of()));
		}
		// C：push 成功（pipeline 将进入 PR 阶段）——由 deriveStage 转到 PULL_REQUEST，
		//    这里兜底：显示 stage success 语义
		if (e.push != null && e.push.getStatus() == RemoteStatus.SUCCESS) {
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null, "PUSH_SUCCESS"),
				new RecoveryPoint(Stage.REMOTE_PUSH, null, completedStages(e), List.of()));
		}
		// H：approval=CONSUMED + 无 successful push -> 显示真实恢复含义（不显示空语义）
		if (e.approval != null && e.approval.getStatus() == RemotePushApprovalStatus.CONSUMED) {
			// 若已存在更新的 PENDING 审批（push authority 已重新请求）-> A 形态
			RemotePushApproval latest = latestApproval(task.getTaskId());
			if (latest != null && latest.getStatus() == RemotePushApprovalStatus.PENDING
					&& !latest.getApprovalId().equals(e.approval.getApprovalId())) {
				return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
					ProgressState.WAITING_HUMAN, null,
					pushApprovalActions(), evidence(task, pipeline, e, null,
						"REMOTE_PUSH_APPROVAL_PENDING"),
					new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
						completedStages(e), List.of()));
			}
			// 无新审批：push authority 将请求新审批或恢复 push
			return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"PUSH_RECOVERING"),
				new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
					completedStages(e), List.of()));
		}
		// 兜底：无审批/无 push 记录 -> 系统准备阶段
		return RecoveryProjection.of(task.getTaskId(), Stage.REMOTE_PUSH,
			ProgressState.WAITING_SYSTEM, null,
			passiveActions(true), evidence(task, pipeline, e, null, "REMOTE_PUSH_PENDING"),
			new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH, completedStages(e),
				List.of()));
	}

	private List<AllowedAction> pushApprovalActions() {
		return List.of(
			action(RecoveryActionType.APPROVE_REMOTE_PUSH, true,
				"Approve the pending remote push"),
			action(RecoveryActionType.REJECT, true, "Reject the pending remote push"),
			action(RecoveryActionType.VIEW_DETAILS, true, "Review push approval details"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	private List<AllowedAction> pushInFlightActions() {
		return List.of(
			action(RecoveryActionType.WAIT, true,
				"Push in flight; wait for the remote side"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.VIEW_DETAILS, true, "Inspect push state"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	/** §5：SUSPECTED_STALL 只给安全动作（WAIT/REFRESH/VIEW_DETAILS + CANCEL），不自动给 Retry。 */
	private List<AllowedAction> stallActions() {
		return List.of(
			action(RecoveryActionType.WAIT, true,
				"可能慢 ≠ 一定挂：等待后续 progress 或明确 timeout 证据"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Inspect push state before deciding"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ---- PULL REQUEST（§七） ----

	private RecoveryProjection pullRequestProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		PullRequestRecord pr = e.pullRequest;
		if (pr == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.PULL_REQUEST,
				ProgressState.WAITING_SYSTEM, null,
				passiveActions(true), evidence(task, pipeline, e, null,
					"PR_NOT_STARTED"),
				new RecoveryPoint(Stage.PULL_REQUEST, Stage.PULL_REQUEST,
					completedStages(e), List.of()));
		}
		if (pr.getStatus() == PullRequestStatus.FAILED) {
			CurrentBlocker blocker = new CurrentBlocker(CODE_PR_FAILED,
				FailureCategory.DELIVERY, "Pull request creation failed",
				"pullRequestStatus=FAILED"
					+ (isBlank(pr.getUrl()) ? "" : " url=" + pr.getUrl()),
				Stage.PULL_REQUEST, DeliveryFailureClass.RECOVERABLE, true);
			return RecoveryProjection.of(task.getTaskId(), Stage.PULL_REQUEST,
				ProgressState.FAILED_RECOVERABLE, blocker,
				List.of(
					action(RecoveryActionType.VIEW_DETAILS, true,
						"Inspect PR provider evidence"),
					action(RecoveryActionType.RETRY_PR, false,
						"RETRY_PR not implemented in V1-B (use RESUME)"),
					action(RecoveryActionType.RESUME, true,
						"Resume delivery; PR creation is retried by delivery authority"),
					action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
					action(RecoveryActionType.CANCEL, true,
						"Cancel the task (destructive)")),
				evidence(task, pipeline, e, blocker, "PR_FAILED"),
				new RecoveryPoint(Stage.PULL_REQUEST, Stage.PULL_REQUEST,
					completedStages(e), continuation(Stage.PULL_REQUEST)));
		}
		// CREATED / OPEN / MERGED / CLOSED -> stage success（不会重复创建 PR）
		return RecoveryProjection.of(task.getTaskId(), Stage.PULL_REQUEST,
			ProgressState.RUNNING, null,
			passiveActions(true), evidence(task, pipeline, e, null,
				"PR_" + pr.getStatus()),
			new RecoveryPoint(Stage.PULL_REQUEST, null, completedStages(e), List.of()));
	}

	// ---- CI（§八） ----

	private RecoveryProjection ciProjection(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e) {
		CiRunRecord ci = e.ciRun;
		if (ci == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.CI,
				ProgressState.WAITING_EXTERNAL, null,
				externalPassiveActions("CI not yet triggered; poller will start it"),
				evidence(task, pipeline, e, null, "CI_NOT_STARTED"),
				new RecoveryPoint(Stage.CI, Stage.CI, completedStages(e), List.of()));
		}
		return switch (ci.getStatus()) {
			case PENDING, RUNNING -> {
				// RUNTIME-RELIABILITY-V1：provider 仍明确 RUNNING；只有 poll 证据缺失（poller 中断）
				// 才允许 SUSPECTED_STALL（lastPolledAt 为空 = 无证据，保持 WAITING_EXTERNAL）
				Instant lastPolled = ci.getLastPolledAt();
				if (lastPolled != null
						&& lastPolled.isBefore(Instant.now().minus(stallPolicy.ciPollStale()))) {
					CurrentBlocker blocker = new CurrentBlocker("CI_POLL_STALLED",
						FailureCategory.DELIVERY,
						"CI poller has not recorded evidence for over "
							+ stallPolicy.ciPollStale().toMinutes() + "m",
						"ciRun=" + ci.getCiRunId() + " lastPolledAt=" + lastPolled,
						Stage.CI, DeliveryFailureClass.TRANSIENT, true);
					yield RecoveryProjection.of(task.getTaskId(), Stage.CI,
						ProgressState.SUSPECTED_STALL, blocker, stallActions(),
						evidence(task, pipeline, e, blocker, "CI_" + ci.getStatus(),
							0, 0, null, ProgressSource.PROVIDER),
						new RecoveryPoint(Stage.CI, Stage.CI, completedStages(e), List.of()));
				}
				yield RecoveryProjection.of(task.getTaskId(), Stage.CI,
					ProgressState.WAITING_EXTERNAL, null,
					ciActiveActions(ci.getStatus()),
					evidence(task, pipeline, e, null, "CI_" + ci.getStatus(),
						0, 0, null, ProgressSource.PROVIDER),
					new RecoveryPoint(Stage.CI, Stage.CI, completedStages(e), List.of()));
			}
			case SUCCESS -> RecoveryProjection.of(task.getTaskId(), Stage.CI,
				ProgressState.RUNNING, null,
				passiveActions(true), evidence(task, pipeline, e, null, "CI_SUCCESS"),
				new RecoveryPoint(Stage.CI, null, completedStages(e), List.of()));
			case FAILED, CANCELLED -> {
				CurrentBlocker blocker = new CurrentBlocker(CODE_CI_FAILED,
					FailureCategory.DELIVERY, "CI check failed",
					"ciRun=" + ci.getCiRunId() + " status=" + ci.getStatus(),
					Stage.CI, DeliveryFailureClass.RECOVERABLE, true);
				yield RecoveryProjection.of(task.getTaskId(), Stage.CI,
					ProgressState.FAILED_RECOVERABLE, blocker,
					List.of(
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect CI failure evidence"),
						action(RecoveryActionType.RECHECK_CI, false,
							"RECHECK_CI not implemented in V1-B (use RESUME)"),
						action(RecoveryActionType.RESUME, true,
							"Resume delivery; CI is re-entered by delivery authority"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, pipeline, e, blocker, "CI_" + ci.getStatus()),
					new RecoveryPoint(Stage.CI, Stage.CI, completedStages(e),
						continuation(Stage.CI)));
			}
		};
	}

	/** CI ACTIVE：不得显示 Retry；只有 WAIT/REFRESH/VIEW_DETAILS + RECHECK_CI(占位禁用)。 */
	private List<AllowedAction> ciActiveActions(CiStatus status) {
		return List.of(
			action(RecoveryActionType.WAIT, true,
				"CI poller is active; wait for the run to settle"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Inspect CI run state (" + status + ")"),
			action(RecoveryActionType.RECHECK_CI, false,
				"RECHECK_CI not implemented in V1-C"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ==================== Pre-delivery（V1-D 实体驱动） ====================

	/** 前半段真实实体快照（PlanRun / ExecutionRecord / ExecutionWorkspace / Review / ChangeSet）。 */
	private record PreDeliverySnapshot(PlanRun planRun, ExecutionRecordDetail execution,
			ExecutionWorkspace workspace, ExecutionWorkspaceReview review, ChangeSet change,
			Instant lastHeartbeatAt, PlanApprovalRequest approval) {

		static PreDeliverySnapshot empty() {
			return new PreDeliverySnapshot(null, null, null, null, null, null, null);
		}
	}

	private PreDeliverySnapshot preDeliverySnapshot(TaskRecord task) {
		PlanRun planRun = isBlank(task.getPlanRunId()) ? null
			: planRunRepository.get(task.getPlanRunId());
		PlanApprovalRequest approval = resolveApproval(task);
		ExecutionRecordDetail execution = latestExecution(task.getTaskId());
		ExecutionWorkspace workspace = promotionService == null ? null
			: promotionService.findWorkspace(task.getTaskId());
		ExecutionWorkspaceReview review = workspace == null ? null
			: safeReview(task.getTaskId());
		ChangeSet change = latestChange(task.getTaskId());
		// RUNTIME-RELIABILITY-V1：EXECUTION 心跳证据 = 最新 RUNNING attempt 的 heartbeatAt
		Instant lastHeartbeat = execution == null || isBlank(execution.jobId()) ? null
			: latestAttemptHeartbeat(execution.jobId());
		return new PreDeliverySnapshot(planRun, execution, workspace, review, change,
			lastHeartbeat, approval);
	}

	private Instant latestAttemptHeartbeat(String jobId) {
		if (executionAttemptRepository == null) {
			return null;
		}
		try {
			List<ExecutionAttempt> attempts = executionAttemptRepository.getByJob(jobId);
			Instant latest = null;
			for (ExecutionAttempt attempt : attempts) {
				if (attempt.getStatus() == ExecutionAttemptStatus.RUNNING
						&& attempt.getHeartbeatAt() != null
						&& (latest == null || attempt.getHeartbeatAt().isAfter(latest))) {
					latest = attempt.getHeartbeatAt();
				}
			}
			return latest;
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	/**
	 * WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1：PLAN_APPROVAL 的唯一 Authority
	 * 是审批实体（PlanApprovalRequest）。按 TaskRecord.approvalId 读取当前审批；
	 * 缺记录/服务不可用时返回 null（由一致性检查兜底 STATE_INCONSISTENCY）。
	 */
	private PlanApprovalRequest resolveApproval(TaskRecord task) {
		if (planApprovalService == null || task == null || isBlank(task.getApprovalId())) {
			return null;
		}
		try {
			return planApprovalService.get(task.getApprovalId());
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private ExecutionRecordDetail latestExecution(String taskId) {
		try {
			List<ExecutionRecordSummary> summaries = executionRecordQueryService == null
				? List.of() : executionRecordQueryService.getAll(null, taskId);
			if (summaries == null || summaries.isEmpty()) {
				return null;
			}
			ExecutionRecordSummary latest = summaries.get(summaries.size() - 1);
			return executionRecordQueryService.get(latest.id()).orElse(null);
		}
		catch (RuntimeException exception) {
			return null; // 查询失败不击穿只读 projection
		}
	}

	private ExecutionWorkspaceReview safeReview(String taskId) {
		try {
			return promotionService.review(taskId);
		}
		catch (RuntimeException exception) {
			return null; // review 生成失败视为无 review 证据
		}
	}

	private ChangeSet latestChange(String taskId) {
		List<ChangeSet> changes = changeService.getChangesByTask(taskId);
		return changes == null || changes.isEmpty() ? null : changes.get(0);
	}

	/** §十二：前半段统一矛盾检测（fail-closed）。 */
	private CurrentBlocker preDeliveryConsistency(TaskRecord task, PreDeliverySnapshot snap) {
		if (snap == null) {
			return null;
		}
		// 1. Task SUCCESS/COMPLETED 但无 SUCCESS Execution record
		if (isTaskCompleted(task) && (snap.execution() == null
				|| !"SUCCESS".equals(snap.execution().status()))) {
			return corruption("task=" + task.getStatus()
				+ " but no SUCCESS execution record");
		}
		// 2. READ_WRITE execution SUCCESS 但 workspace missing
		if (task.getExecutionMode() == ExecutionMode.READ_WRITE
				&& snap.execution() != null && "SUCCESS".equals(snap.execution().status())
				&& snap.workspace() == null) {
			return corruption("READ_WRITE execution SUCCESS but execution workspace missing");
		}
		// 3. Change APPROVED/COMMITTED 但 review incomplete
		if (snap.change() != null
				&& (snap.change().getStatus() == ChangeStatus.APPROVED
					|| snap.change().getStatus() == ChangeStatus.COMMITTED)
				&& snap.workspace() != null && snap.review() != null
				&& !snap.review().isComplete()) {
			return corruption("change=" + snap.change().getStatus()
				+ " but review incomplete: " + String.join("; ", snap.review().getIncompleteReasons()));
		}
		// 4. PROMOTED workspace 但 change workspaceId 不匹配
		if (snap.workspace() != null
				&& snap.workspace().getStatus() == ExecutionWorkspaceStatus.PROMOTED
				&& snap.change() != null && !isBlank(snap.workspace().getId())
				&& !isBlank(snap.change().getWorkspaceId())
				&& !snap.workspace().getId().equals(snap.change().getWorkspaceId())) {
			return corruption("workspace=" + snap.workspace().getId()
				+ " but change.workspaceId=" + snap.change().getWorkspaceId());
		}
		// 5. execution record taskId 不匹配
		if (snap.execution() != null && !isBlank(snap.execution().taskId())
				&& !task.getTaskId().equals(snap.execution().taskId())) {
			return corruption("executionRecord.taskId=" + snap.execution().taskId()
				+ " but task=" + task.getTaskId());
		}
		// 6. execution RUNNING 但 completedAt 已存在（数据矛盾，不是 stall）
		if (snap.execution() != null && "RUNNING".equals(snap.execution().status())
				&& snap.execution().completedAt() != null) {
			return corruption("execution=RUNNING but completedAt="
				+ snap.execution().completedAt());
		}
		// WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1（阶段依赖 Gate）：
		// 7. Approval 缺失 + PlanRun 存在 → 下游反推上游（审批记录必须存在）
		if (snap.approval() == null && snap.planRun() != null) {
			return corruption("approval record missing but planRun exists: "
				+ snap.planRun().getId());
		}
		// 8. READ_WRITE Workspace 已准备但 Approval 未发生（无审批记录且无 PlanRun）→ 非法
		if (task.getExecutionMode() == ExecutionMode.READ_WRITE
				&& snap.approval() == null
				&& snap.workspace() != null
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.FAILED) {
			return corruption("READ_WRITE workspace prepared before plan approval "
				+ "(approval missing): workspace=" + snap.workspace().getId());
		}
		// 9. Approval PENDING + Workspace 已准备 → 非法（PENDING 时 Workspace 不得开始）
		if (snap.approval() != null
				&& snap.approval().getStatus() == ApprovalStatus.PENDING
				&& snap.workspace() != null
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.FAILED) {
			return corruption("approval=PENDING but workspace prepared: "
				+ snap.workspace().getId());
		}
		// 10. Approval REJECTED + PlanRun/Execution 存在 → 非法（REJECTED 后不得执行）
		if (snap.approval() != null
				&& snap.approval().getStatus() == ApprovalStatus.REJECTED
				&& (snap.planRun() != null || snap.execution() != null)) {
			return corruption("approval=REJECTED but planRun/execution exists");
		}
		// 11. 审批与 Task 不匹配（历史审批误连当前 Task）→ 不得完成当前 Approval。
		//     requestId == taskId 是 TaskCenterService.create 时建立的契约。
		if (snap.approval() != null && !task.getTaskId().equals(snap.approval().getRequestId())) {
			return corruption("approval requestId=" + snap.approval().getRequestId()
				+ " does not match task=" + task.getTaskId());
		}
		// 8. execution SUCCESS 但 workspace 从未 READY（CREATING/FAILED）→ Code Generation
		//    依赖 Workspace 未满足。
		if (snap.execution() != null && "SUCCESS".equals(snap.execution().status())
				&& snap.workspace() != null
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.READY
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.COMPLETED
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.PROMOTED) {
			return corruption("execution SUCCESS but workspace="
				+ snap.workspace().getStatus());
		}
		return null;
	}

	private RecoveryProjection preDeliveryProjection(TaskRecord task, PreDeliverySnapshot snap) {
		Stage stage = preDeliveryStage(task, snap);
		return switch (stage) {
			case PLANNING -> planningProjection(task, snap);
			case PLAN_APPROVAL -> planApprovalProjection(task, snap);
			case WORKSPACE_PREPARATION -> workspacePreparationProjection(task, snap);
			case CODE_GENERATION -> codeGenerationProjection(task, snap);
			case EXECUTION -> executionProjection(task, snap);
			case REVIEW -> reviewProjection(task, snap);
			case PROMOTION -> promotionProjection(task, snap);
			case CHANGE -> changePreDeliveryProjection(task, snap);
			default -> RecoveryProjection.of(task.getTaskId(), stage, ProgressState.RUNNING,
				null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, stage.name()),
				new RecoveryPoint(stage, stage, frontCompletedStages(snap), List.of()));
		};
	}

	/** 前半段 stage 推导：按最强实体证据（Change > Workspace > Execution > PlanRun > Task）。 */
	private Stage preDeliveryStage(TaskRecord task, PreDeliverySnapshot snap) {
		if (snap == null) {
			return Stage.PLANNING;
		}
		if (snap.change() != null) {
			return Stage.CHANGE;
		}
		if (snap.workspace() != null) {
			return switch (snap.workspace().getStatus()) {
				case PROMOTED -> Stage.CHANGE; // 等待 change 产出
				case PROMOTING -> Stage.PROMOTION;
				case PROMOTION_FAILED, REJECTED -> Stage.PROMOTION;
				case COMPLETED -> (snap.execution() != null
					&& "SUCCESS".equals(snap.execution().status()))
					? Stage.REVIEW : Stage.EXECUTION;
				case READY -> snap.execution() != null ? Stage.EXECUTION
					: Stage.CODE_GENERATION;
				case CREATING -> Stage.WORKSPACE_PREPARATION;
				// FAILURE-DIAGNOSTICS-V1：Workspace FAILED 可能是下游执行失败被污染的标记；
				// 存在失败的执行记录时优先执行阶段（执行投影会用诊断给出准确 blocker），
				// 只有真实 Workspace 准备失败（无失败执行）才投影 WORKSPACE_PREPARATION。
				case FAILED -> (snap.execution() != null
					&& "FAILED".equals(snap.execution().status()))
						? Stage.EXECUTION : Stage.WORKSPACE_PREPARATION;
			};
		}
		if (snap.execution() != null) {
			return Stage.EXECUTION;
		}
		if (snap.planRun() == null) {
			// WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1：无 PlanRun 时按审批
			// Authority 定阶段——PENDING/REJECTED 投影 PLAN_APPROVAL（WAITING/FAILED）。
			if (snap.approval() != null
					&& (snap.approval().getStatus() == ApprovalStatus.PENDING
						|| snap.approval().getStatus() == ApprovalStatus.REJECTED)) {
				return Stage.PLAN_APPROVAL;
			}
			return switch (task.getStatus()) {
				case APPROVED -> Stage.PLAN_APPROVAL;
				case CODING, TESTING, RUNNING -> Stage.WORKSPACE_PREPARATION;
				default -> Stage.PLANNING;
			};
		}
		return switch (snap.planRun().getStatus()) {
			case DRAFT -> Stage.PLANNING;
			case RUNNING -> task.getStatus() == TaskStatus.CODING
				|| task.getStatus() == TaskStatus.TESTING
				? Stage.WORKSPACE_PREPARATION : Stage.PLANNING;
			case WAITING_APPROVAL -> Stage.PLAN_APPROVAL;
			case SUCCESS -> Stage.WORKSPACE_PREPARATION;
			case FAILED, NEEDS_INTERVENTION, REPLAN_REQUIRED, ABORTED -> Stage.EXECUTION;
		};
	}

	// ---- PLANNING（§二） ----

	private RecoveryProjection planningProjection(TaskRecord task, PreDeliverySnapshot snap) {
		PlanRun planRun = snap.planRun();
		if (planRun == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.PLANNING,
				ProgressState.WAITING_SYSTEM, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "PLAN_NOT_STARTED"),
				new RecoveryPoint(Stage.PLANNING, Stage.PLANNING, List.of(), List.of()));
		}
		if (planRun.getStatus() == PlanRunStatus.DRAFT
				|| planRun.getStatus() == PlanRunStatus.RUNNING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.PLANNING,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null,
					"PLAN_" + planRun.getStatus()),
				new RecoveryPoint(Stage.PLANNING, Stage.PLANNING, List.of(), List.of()));
		}
		// planner 失败（blocker 取真实 planRun.error；REPLAN 无安全 authority -> 禁用）
		CurrentBlocker blocker = new CurrentBlocker("PLANNER_FAILED", FailureCategory.UNKNOWN,
			"Plan generation failed: " + planRun.getStatus(),
			planRun.getError() == null ? "" : planRun.getError(),
			Stage.PLANNING, DeliveryFailureClass.HUMAN_REQUIRED, false);
		return RecoveryProjection.of(task.getTaskId(), Stage.PLANNING,
			ProgressState.FAILED_TERMINAL, blocker,
			List.of(
				action(RecoveryActionType.VIEW_DETAILS, true, "Inspect planner error"),
				action(RecoveryActionType.REPLAN, false,
					"REPLAN not implemented in V1-D (no safe authority)"),
				action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
				action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)")),
			evidence(task, null, DeliveryEntities.empty(), blocker, "PLANNER_FAILED"),
			new RecoveryPoint(Stage.PLANNING, null, List.of(), List.of()));
	}

	// ---- PLAN_APPROVAL（§二） ----

	private RecoveryProjection planApprovalProjection(TaskRecord task, PreDeliverySnapshot snap) {
		PlanApprovalRequest approval = snap.approval();
		ApprovalStatus status = approval == null ? null : approval.getStatus();
		if (status == ApprovalStatus.PENDING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.PLAN_APPROVAL,
				ProgressState.WAITING_HUMAN, null,
				planApprovalActions(),
				evidence(task, null, DeliveryEntities.empty(), null, "PLAN_APPROVAL_PENDING"),
				new RecoveryPoint(Stage.PLAN_APPROVAL, Stage.PLAN_APPROVAL,
					frontCompletedStages(snap), List.of()));
		}
		if (status == ApprovalStatus.REJECTED) {
			return RecoveryProjection.of(task.getTaskId(), Stage.PLAN_APPROVAL,
				ProgressState.FAILED_TERMINAL, null,
				terminalActions(task, Stage.PLAN_APPROVAL),
				evidence(task, null, DeliveryEntities.empty(), null, "PLAN_APPROVAL_REJECTED"),
				new RecoveryPoint(Stage.PLAN_APPROVAL, null,
					frontCompletedStages(snap), List.of()));
		}
		// APPROVED（已批准未消费）与 CONSUMED：执行中/等待推进
		return RecoveryProjection.of(task.getTaskId(), Stage.PLAN_APPROVAL,
			ProgressState.RUNNING, null, passiveActions(true),
			evidence(task, null, DeliveryEntities.empty(), null,
				status == ApprovalStatus.CONSUMED ? "PLAN_APPROVAL_CONSUMED"
					: "PLAN_APPROVED_NOT_CONSUMED"),
			new RecoveryPoint(Stage.PLAN_APPROVAL, null, frontCompletedStages(snap), List.of()));
	}

	private List<AllowedAction> planApprovalActions() {
		return List.of(
			action(RecoveryActionType.APPROVE_PLAN, true, "Approve the plan to continue"),
			action(RecoveryActionType.REJECT, true, "Reject the plan"),
			action(RecoveryActionType.VIEW_DETAILS, true, "Review plan details"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ---- WORKSPACE_PREPARATION（§四） ----

	private RecoveryProjection workspacePreparationProjection(TaskRecord task,
			PreDeliverySnapshot snap) {
		ExecutionWorkspace workspace = snap.workspace();
		if (workspace == null) {
			return RecoveryProjection.of(task.getTaskId(), Stage.WORKSPACE_PREPARATION,
				ProgressState.WAITING_SYSTEM, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "WORKSPACE_PENDING"),
				new RecoveryPoint(Stage.WORKSPACE_PREPARATION, Stage.WORKSPACE_PREPARATION,
					frontCompletedStages(snap), List.of()));
		}
		if (workspace.getStatus() == ExecutionWorkspaceStatus.CREATING) {
			return RecoveryProjection.of(task.getTaskId(), Stage.WORKSPACE_PREPARATION,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "WORKSPACE_CREATING"),
				new RecoveryPoint(Stage.WORKSPACE_PREPARATION, Stage.WORKSPACE_PREPARATION,
					frontCompletedStages(snap), List.of()));
		}
		// FAILED：不自动重建 workspace（无 authority）-> 人工介入
		CurrentBlocker blocker = new CurrentBlocker("WORKSPACE_FAILED", FailureCategory.ENVIRONMENT,
			"Execution workspace preparation failed", "status=" + workspace.getStatus(),
			Stage.WORKSPACE_PREPARATION, DeliveryFailureClass.HUMAN_REQUIRED, false);
		return RecoveryProjection.of(task.getTaskId(), Stage.WORKSPACE_PREPARATION,
			ProgressState.FAILED_TERMINAL, blocker,
			List.of(
				action(RecoveryActionType.VIEW_DETAILS, true,
					"Inspect workspace failure evidence"),
				action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
				action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)")),
			evidence(task, null, DeliveryEntities.empty(), blocker, "WORKSPACE_FAILED"),
			new RecoveryPoint(Stage.WORKSPACE_PREPARATION, null,
				frontCompletedStages(snap), List.of()));
	}

	// ---- CODE_GENERATION（§三） ----

	private RecoveryProjection codeGenerationProjection(TaskRecord task,
			PreDeliverySnapshot snap) {
		return RecoveryProjection.of(task.getTaskId(), Stage.CODE_GENERATION,
			ProgressState.WAITING_SYSTEM, null, passiveActions(true),
			evidence(task, null, DeliveryEntities.empty(), null, "CODE_GENERATION_PENDING"),
			new RecoveryPoint(Stage.CODE_GENERATION, Stage.CODE_GENERATION,
				frontCompletedStages(snap), List.of()));
	}

	// ---- EXECUTION（§三） ----

	private RecoveryProjection executionProjection(TaskRecord task, PreDeliverySnapshot snap) {
		ExecutionRecordDetail execution = snap.execution();
		PlanRun planRun = snap.planRun();
		if (execution == null) {
			// plan-run 失败（真实 planRun.error）或执行排队
			if (planRun != null && (planRun.getStatus() == PlanRunStatus.FAILED
					|| planRun.getStatus() == PlanRunStatus.NEEDS_INTERVENTION
					|| planRun.getStatus() == PlanRunStatus.REPLAN_REQUIRED
					|| planRun.getStatus() == PlanRunStatus.ABORTED)) {
				boolean aborted = planRun.getStatus() == PlanRunStatus.ABORTED;
				CurrentBlocker blocker = new CurrentBlocker("EXECUTION_FAILED",
					FailureCategory.UNKNOWN, "Execution failed: " + planRun.getStatus(),
					planRun.getError() == null ? "" : planRun.getError(),
					Stage.EXECUTION, aborted ? DeliveryFailureClass.FATAL
						: DeliveryFailureClass.HUMAN_REQUIRED, false);
				return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
					ProgressState.FAILED_TERMINAL, blocker,
					List.of(
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect execution failure evidence"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, null, DeliveryEntities.empty(), blocker, "EXECUTION_FAILED"),
					new RecoveryPoint(Stage.EXECUTION, null, frontCompletedStages(snap),
						List.of()));
			}
			return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
				ProgressState.WAITING_SYSTEM, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "EXECUTION_QUEUED"),
				new RecoveryPoint(Stage.EXECUTION, Stage.EXECUTION,
					frontCompletedStages(snap), List.of()));
		}
		String status = execution.status() == null ? "" : execution.status();
		switch (status) {
			case "RUNNING", "STARTING" -> {
				// RUNTIME-RELIABILITY-V1：EXECUTION 心跳证据 -> SUSPECTED_STALL（无心跳证据则保持 RUNNING）
				Instant heartbeat = snap.lastHeartbeatAt();
				ProgressState state = interpretStall(Stage.EXECUTION, heartbeat, Instant.now(),
					ProgressSource.PROCESS);
				if (state == ProgressState.SUSPECTED_STALL) {
					CurrentBlocker blocker = new CurrentBlocker("EXECUTION_STALLED",
						FailureCategory.UNKNOWN,
						"Execution has been running without heartbeat for over "
							+ stallPolicy.softStall(Stage.EXECUTION).toMinutes() + "m",
						"lastHeartbeat=" + heartbeat, Stage.EXECUTION,
						DeliveryFailureClass.TRANSIENT, true);
					return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
						ProgressState.SUSPECTED_STALL, blocker, stallActions(),
						evidence(task, null, DeliveryEntities.empty(), blocker,
							"EXECUTION_RUNNING", 0, 0, null, ProgressSource.PROCESS,
							heartbeat),
						new RecoveryPoint(Stage.EXECUTION, Stage.EXECUTION,
							frontCompletedStages(snap), List.of()));
				}
				return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
					ProgressState.RUNNING, null, passiveActions(true),
					evidence(task, null, DeliveryEntities.empty(), null, "EXECUTION_RUNNING",
						0, 0, null, ProgressSource.PROCESS, heartbeat),
					new RecoveryPoint(Stage.EXECUTION, Stage.EXECUTION,
						frontCompletedStages(snap), List.of()));
			}
			case "SUCCESS" -> {
				return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
					ProgressState.RUNNING, null, passiveActions(true),
					evidence(task, null, DeliveryEntities.empty(), null, "EXECUTION_SUCCESS"),
					new RecoveryPoint(Stage.EXECUTION, null, frontCompletedStages(snap),
						List.of()));
			}
			case "WAITING_APPROVAL" -> {
				return RecoveryProjection.of(task.getTaskId(), Stage.EXECUTION,
					ProgressState.WAITING_HUMAN, null,
					List.of(
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect what the execution is waiting for"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, null, DeliveryEntities.empty(), null,
						"EXECUTION_WAITING_APPROVAL"),
					new RecoveryPoint(Stage.EXECUTION, Stage.EXECUTION,
						frontCompletedStages(snap), List.of()));
			}
			default -> {
				// FAILED：transient -> FAILED_RECOVERABLE + RETRY；deterministic -> HUMAN_REQUIRED
				FailureDiagnosis diagnosis = safeDiagnose(task.getTaskId());
				boolean retryable = diagnosis != null && diagnosis.retryable();
				DeliveryFailureClass failureClass = retryable
					? DeliveryFailureClass.RECOVERABLE : DeliveryFailureClass.HUMAN_REQUIRED;
				// FAILURE-DIAGNOSTICS-V1：失败阶段从诊断推导（Code Generation→CODE_GENERATION 等），
				// 不再硬编码 EXECUTION——主流程 Blocker 直接显示准确失败阶段。
				Stage failedStage = stageFromDiagnosis(diagnosis);
				CurrentBlocker blocker = diagnosis != null
					? blockerFrom(diagnosis, failedStage, failureClass)
					: new CurrentBlocker("EXECUTION_FAILED", FailureCategory.UNKNOWN,
						"Execution failed", detail(execution), failedStage, failureClass,
						retryable);
				List<AllowedAction> actions = new ArrayList<>(List.of(
					action(RecoveryActionType.VIEW_DETAILS, true,
						"Inspect execution failure evidence"),
					action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
					action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)")));
				if (retryable) {
					actions.add(1, retryAction(task));
				}
				Budget budget = budgetFor(task, diagnosis, actions);
				actions = applyBudget(actions, budget);
				return RecoveryProjection.of(task.getTaskId(), failedStage,
					retryable ? ProgressState.FAILED_RECOVERABLE : ProgressState.FAILED_TERMINAL,
					blocker, actions,
					evidence(task, null, DeliveryEntities.empty(), blocker, "EXECUTION_FAILED",
						budget.attempt(), budget.maxAttempts()),
					new RecoveryPoint(failedStage, retryable ? failedStage : null,
						frontCompletedStages(snap),
						retryable ? fullContinuation(failedStage) : List.of()));
			}
		}
	}

	private static String detail(ExecutionRecordDetail execution) {
		StringBuilder detail = new StringBuilder();
		if (execution.errorCode() != null && !execution.errorCode().isBlank()) {
			detail.append("errorCode=").append(execution.errorCode());
		}
		if (execution.errorMessage() != null && !execution.errorMessage().isBlank()) {
			if (!detail.isEmpty()) {
				detail.append(' ');
			}
			detail.append("message=").append(execution.errorMessage());
		}
		if (execution.workspace() != null && !execution.workspace().isBlank()) {
			if (!detail.isEmpty()) {
				detail.append(' ');
			}
			detail.append("workingDirectory=").append(execution.workspace());
		}
		return detail.toString();
	}

	// ---- REVIEW（§五） ----

	private RecoveryProjection reviewProjection(TaskRecord task, PreDeliverySnapshot snap) {
		ExecutionWorkspaceReview review = snap.review();
		boolean complete = review != null && review.isComplete();
		String reasons = review == null ? "missing review evidence"
			: String.join("; ", review.getIncompleteReasons());
		String externalState = complete ? "REVIEW_COMPLETE" : "REVIEW_INCOMPLETE";
		// review gate 不是 Failure：blocker=null；真实 reason 放 evidence.lastError
		return RecoveryProjection.of(task.getTaskId(), Stage.REVIEW,
			ProgressState.WAITING_HUMAN, null,
			reviewGateActions(complete, reasons),
			evidence(task, null, DeliveryEntities.empty(), null, externalState,
				0, 0, reasons),
			new RecoveryPoint(Stage.REVIEW, Stage.REVIEW, frontCompletedStages(snap),
				List.of()));
	}

	private List<AllowedAction> reviewGateActions(boolean reviewComplete, String reasons) {
		return List.of(
			action(RecoveryActionType.PROMOTE, reviewComplete,
				reviewComplete ? "Promote the reviewed workspace"
					: "Review incomplete: " + reasons),
			action(RecoveryActionType.VIEW_DETAILS, true,
				"Inspect review diff and incomplete reasons"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	// ---- PROMOTION（§六） ----

	private RecoveryProjection promotionProjection(TaskRecord task, PreDeliverySnapshot snap) {
		ExecutionWorkspace workspace = snap.workspace();
		ExecutionWorkspaceStatus status = workspace == null
			? ExecutionWorkspaceStatus.CREATING : workspace.getStatus();
		return switch (status) {
			case PROMOTING -> RecoveryProjection.of(task.getTaskId(), Stage.PROMOTION,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "PROMOTING"),
				new RecoveryPoint(Stage.PROMOTION, Stage.PROMOTION,
					frontCompletedStages(snap), List.of()));
			case PROMOTED -> RecoveryProjection.of(task.getTaskId(), Stage.PROMOTION,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "PROMOTED"),
				new RecoveryPoint(Stage.PROMOTION, null, frontCompletedStages(snap),
					List.of()));
			case PROMOTION_FAILED -> {
				CurrentBlocker blocker = new CurrentBlocker("PROMOTION_FAILED",
					FailureCategory.ENVIRONMENT,
					"Execution workspace promotion failed",
					promotionReason(workspace), Stage.PROMOTION,
					DeliveryFailureClass.RECOVERABLE, true);
				yield RecoveryProjection.of(task.getTaskId(), Stage.PROMOTION,
					ProgressState.FAILED_RECOVERABLE, blocker,
					List.of(
						action(RecoveryActionType.PROMOTE, true,
							"Retry promotion (promote() accepts PROMOTION_FAILED)"),
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect promotion failure evidence"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, null, DeliveryEntities.empty(), blocker, "PROMOTION_FAILED"),
					new RecoveryPoint(Stage.PROMOTION, Stage.PROMOTION,
						frontCompletedStages(snap), fullContinuation(Stage.PROMOTION)));
			}
			case REJECTED -> {
				CurrentBlocker blocker = new CurrentBlocker("PROMOTION_REJECTED",
					FailureCategory.UNKNOWN, "Execution workspace was rejected",
					promotionReason(workspace), Stage.PROMOTION,
					DeliveryFailureClass.HUMAN_REQUIRED, false);
				yield RecoveryProjection.of(task.getTaskId(), Stage.PROMOTION,
					ProgressState.FAILED_TERMINAL, blocker,
					List.of(
						action(RecoveryActionType.VIEW_DETAILS, true,
							"Inspect rejection evidence"),
						action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
						action(RecoveryActionType.CANCEL, true,
							"Cancel the task (destructive)")),
					evidence(task, null, DeliveryEntities.empty(), blocker, "PROMOTION_REJECTED"),
					new RecoveryPoint(Stage.PROMOTION, null, frontCompletedStages(snap),
						List.of()));
			}
			default -> RecoveryProjection.of(task.getTaskId(), Stage.PROMOTION,
				ProgressState.WAITING_HUMAN, null,
				List.of(
					action(RecoveryActionType.PROMOTE, true,
						"Promote the workspace to continue delivery"),
					action(RecoveryActionType.VIEW_DETAILS, true,
						"Inspect workspace state"),
					action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
					action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)")),
				evidence(task, null, DeliveryEntities.empty(), null, "PROMOTION_PENDING"),
				new RecoveryPoint(Stage.PROMOTION, Stage.PROMOTION,
					frontCompletedStages(snap), List.of()));
		};
	}

	private static String promotionReason(ExecutionWorkspace workspace) {
		if (workspace == null) {
			return "workspace missing";
		}
		String reason = workspace.getPromotionReason() == null ? ""
			: workspace.getPromotionReason();
		if (workspace.getPromotionErrorCode() != null
				&& !workspace.getPromotionErrorCode().isBlank()) {
			reason = workspace.getPromotionErrorCode() + (reason.isBlank() ? "" : ": " + reason);
		}
		return reason.isBlank() ? "status=" + workspace.getStatus() : reason;
	}

	// ---- CHANGE（前半段，§七：Review/Promotion/Change Approval 三概念分离） ----

	private RecoveryProjection changePreDeliveryProjection(TaskRecord task,
			PreDeliverySnapshot snap) {
		ChangeSet change = snap.change();
		if (change == null) {
			// workspace 已 PROMOTED，等待 change 产出
			return RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_SYSTEM, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null, "CHANGE_PENDING"),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, frontCompletedStages(snap),
					List.of()));
		}
		return switch (change.getStatus()) {
			case CREATED -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_HUMAN, null, changeStartReviewActions(),
				evidence(task, null, DeliveryEntities.empty(), null, "CHANGE_CREATED"),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, frontCompletedStages(snap),
					List.of()));
			case REVIEWING -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.WAITING_HUMAN, null, changeApproveActions(),
				evidence(task, null, DeliveryEntities.empty(), null, "CHANGE_REVIEWING"),
				new RecoveryPoint(Stage.CHANGE, Stage.CHANGE, frontCompletedStages(snap),
					List.of()));
			case APPROVED, COMMITTED -> RecoveryProjection.of(task.getTaskId(), Stage.CHANGE,
				ProgressState.RUNNING, null, passiveActions(true),
				evidence(task, null, DeliveryEntities.empty(), null,
					"CHANGE_" + change.getStatus()),
				new RecoveryPoint(Stage.CHANGE, null, frontCompletedStages(snap), List.of()));
			case REJECTED -> blockedProjection(task, null, DeliveryEntities.empty(),
				new CurrentBlocker(CODE_CHANGE_REJECTED, FailureCategory.UNKNOWN,
					"Change set was rejected", "change=" + change.getChangeId(),
					Stage.CHANGE, DeliveryFailureClass.HUMAN_REQUIRED, false));
		};
	}

	/** 前半段已完成阶段（实体感知）。 */
	private List<Stage> frontCompletedStages(PreDeliverySnapshot snap) {
		List<Stage> completed = new ArrayList<>();
		if (snap == null) {
			return completed;
		}
		// WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1：PLANNING / PLAN_APPROVAL 的
		// 完成依据是审批 Authority（PlanApprovalRequest），不得用 PlanRun 等下游实体反推
		// 上游状态。PlanRun 只作为一致性证据（preDeliveryConsistency 兜底）。
		if (snap.approval() != null) {
			completed.add(Stage.PLANNING);
			if (snap.approval().getStatus() == ApprovalStatus.CONSUMED) {
				completed.add(Stage.PLAN_APPROVAL);
			}
		}
		if (snap.workspace() != null
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.CREATING
				&& snap.workspace().getStatus() != ExecutionWorkspaceStatus.FAILED) {
			completed.add(Stage.WORKSPACE_PREPARATION);
		}
		if (snap.execution() != null && "SUCCESS".equals(snap.execution().status())) {
			completed.add(Stage.CODE_GENERATION);
			completed.add(Stage.EXECUTION);
		}
		if (snap.execution() != null && "SUCCESS".equals(snap.execution().status())
				&& snap.review() != null && snap.review().isComplete()) {
			// REVIEW 必须排在 EXECUTION 之后：仅凭孤立 review 证据不得越级标记完成
			completed.add(Stage.REVIEW);
		}
		if ((snap.workspace() != null
				&& snap.workspace().getStatus() == ExecutionWorkspaceStatus.PROMOTED)
				|| (snap.change() != null
					&& snap.change().getStatus() == ChangeStatus.COMMITTED)) {
			completed.add(Stage.PROMOTION);
		}
		if (snap.change() != null) {
			completed.add(Stage.CHANGE);
		}
		return completed;
	}

	/** 全主链延续（前半段 + Delivery）。 */
	private static List<Stage> fullContinuation(Stage from) {
		Stage[] chain = { Stage.PLANNING, Stage.PLAN_APPROVAL, Stage.WORKSPACE_PREPARATION,
			Stage.CODE_GENERATION, Stage.EXECUTION, Stage.REVIEW, Stage.PROMOTION,
			Stage.CHANGE, Stage.VALIDATION, Stage.QUALITY_GATE, Stage.COMMIT,
			Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI };
		List<Stage> result = new ArrayList<>();
		boolean started = false;
		for (Stage stage : chain) {
			if (stage == from) {
				started = true;
			}
			if (started) {
				result.add(stage);
			}
		}
		return result;
	}

	// ==================== Stage derivation（实体驱动，镜像 reconcile 顺序） ====================

	/** pipeline RUNNING / WAITING_APPROVAL 时的当前 stage（真实实体推导）。 */
	private Stage deriveStage(DeliveryPipeline pipeline, DeliveryEntities e) {
		if (e.ciRun != null) {
			return Stage.CI;
		}
		if (e.pullRequest != null) {
			return Stage.CI; // PR 已存在 -> CI 阶段（等待/执行 CI）
		}
		if (e.push != null) {
			return switch (e.push.getStatus()) {
				case SUCCESS -> Stage.PULL_REQUEST;
				case FAILED -> Stage.REMOTE_PUSH;
				default -> Stage.REMOTE_PUSH; // PENDING / PUSHING
			};
		}
		if (e.approval != null) {
			return Stage.REMOTE_PUSH;
		}
		if (e.commit != null) {
			return e.commit.getStatus() == CommitStatus.SUCCESS
				? Stage.REMOTE_PUSH : Stage.COMMIT;
		}
		if (e.gate != null) {
			return e.gate.getDecision() == QualityGateDecision.PASS
				? Stage.COMMIT : Stage.QUALITY_GATE;
		}
		if (e.validation != null) {
			return e.validation.getStatus() == ValidationStatus.SUCCESS
					|| e.validation.getStatus() == ValidationStatus.SKIPPED
				? Stage.QUALITY_GATE : Stage.VALIDATION;
		}
		if (e.change != null) {
			return e.change.getStatus() == ChangeStatus.APPROVED
					|| e.change.getStatus() == ChangeStatus.COMMITTED
				? Stage.VALIDATION : Stage.CHANGE;
		}
		return Stage.CHANGE;
	}

	/** pipeline FAILED 时的失败 stage（bindings + diagnosis 细化）。 */
	private Stage deriveFailedStage(DeliveryPipeline pipeline, DeliveryEntities e,
			FailureDiagnosis diagnosis) {
		if (e.ciRun != null) {
			return Stage.CI;
		}
		if (e.pullRequest != null) {
			return Stage.PULL_REQUEST;
		}
		if (e.push != null) {
			return Stage.REMOTE_PUSH;
		}
		if (e.approval != null) {
			return Stage.REMOTE_PUSH;
		}
		if (e.commit != null) {
			return e.commit.getStatus() == CommitStatus.SUCCESS ? Stage.REMOTE_PUSH : Stage.COMMIT;
		}
		if (e.gate != null) {
			return Stage.QUALITY_GATE;
		}
		if (e.validation != null) {
			return Stage.VALIDATION;
		}
		if (e.change != null) {
			return Stage.CHANGE;
		}
		// 无实体时用 diagnosis stage 标签兜底
		if (diagnosis != null) {
			return stageFromDiagnosis(diagnosis, Stage.CHANGE);
		}
		return Stage.CHANGE;
	}

	private Stage stageFromDiagnosis(FailureDiagnosis diagnosis, Stage fallback) {
		String label = diagnosis.stage() == null ? "" : diagnosis.stage();
		return switch (label) {
			case "Push" -> Stage.REMOTE_PUSH;
			case "Validation" -> Stage.VALIDATION;
			case "CI" -> Stage.CI;
			case "QUALITY_GATE" -> Stage.QUALITY_GATE;
			case "Commit" -> Stage.COMMIT;
			default -> fallback;
		};
	}

	private static boolean isPushTimeout(DeliveryPipeline pipeline) {
		String reason = pipeline.getFailureReason() == null ? "" : pipeline.getFailureReason();
		return (reason.contains("Remote push failed") || reason.contains("git push failed"))
			&& (reason.contains("timed out") || reason.contains("Command timed out after"));
	}

	// ==================== Recovery Point（§十） ====================

	private RecoveryPoint failureRecoveryPoint(Stage stage, ProgressState state,
			DeliveryEntities e) {
		List<Stage> completed = completedStages(e);
		if (state == ProgressState.FAILED_TERMINAL) {
			return new RecoveryPoint(stage, null, completed, List.of());
		}
		return new RecoveryPoint(stage, stage, completed, continuation(stage));
	}

	/** 失败点起的延续链：后续可能重新执行/继续，不是说已成功阶段一定重跑。 */
	private static List<Stage> continuation(Stage from) {
		return switch (from) {
			case CHANGE -> List.of(Stage.CHANGE, Stage.VALIDATION, Stage.QUALITY_GATE,
				Stage.COMMIT, Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI);
			case VALIDATION -> List.of(Stage.VALIDATION, Stage.QUALITY_GATE,
				Stage.COMMIT, Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI);
			case QUALITY_GATE -> List.of(Stage.QUALITY_GATE, Stage.COMMIT,
				Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI);
			case COMMIT -> List.of(Stage.COMMIT, Stage.REMOTE_PUSH,
				Stage.PULL_REQUEST, Stage.CI);
			case REMOTE_PUSH -> List.of(Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI);
			case PULL_REQUEST -> List.of(Stage.PULL_REQUEST, Stage.CI);
			case CI -> List.of(Stage.CI);
			default -> List.of();
		};
	}

	private static List<Stage> stageList(Stage stage) {
		return List.of(stage);
	}

	/** 实体感知的已完成阶段：只有已成功/已消费的实体才计入（恢复时不会重新执行）。 */
	private List<Stage> completedStages(DeliveryEntities e) {
		List<Stage> completed = new ArrayList<>();
		if (e.change != null && (e.change.getStatus() == ChangeStatus.APPROVED
				|| e.change.getStatus() == ChangeStatus.COMMITTED)) {
			completed.add(Stage.CHANGE);
		}
		if (e.validation != null && (e.validation.getStatus() == ValidationStatus.SUCCESS
				|| e.validation.getStatus() == ValidationStatus.SKIPPED)) {
			completed.add(Stage.VALIDATION);
		}
		if (e.gate != null && e.gate.getDecision() == QualityGateDecision.PASS) {
			completed.add(Stage.QUALITY_GATE);
		}
		if (e.commit != null && e.commit.getStatus() == CommitStatus.SUCCESS) {
			completed.add(Stage.COMMIT);
		}
		if (e.push != null && e.push.getStatus() == RemoteStatus.SUCCESS) {
			completed.add(Stage.REMOTE_PUSH);
		}
		if (e.pullRequest != null && e.pullRequest.getStatus() != PullRequestStatus.FAILED) {
			completed.add(Stage.PULL_REQUEST);
		}
		if (e.ciRun != null && e.ciRun.getStatus() == CiStatus.SUCCESS) {
			completed.add(Stage.CI);
		}
		return completed;
	}

	// ==================== Actions ====================

	private List<AllowedAction> passiveActions(boolean withCancel) {
		List<AllowedAction> actions = new ArrayList<>(List.of(
			action(RecoveryActionType.WAIT, true,
				"No intervention required; returns current projection"),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.VIEW_DETAILS, true, "Inspect current progress")));
		if (withCancel) {
			actions.add(action(RecoveryActionType.CANCEL, true,
				"Cancel the task (destructive)"));
		}
		return actions;
	}

	private List<AllowedAction> externalPassiveActions(String reason) {
		return List.of(
			action(RecoveryActionType.WAIT, true, "Informational: " + reason),
			action(RecoveryActionType.REFRESH, true, "Re-read the projection"),
			action(RecoveryActionType.VIEW_DETAILS, true, "Inspect external state"),
			action(RecoveryActionType.CANCEL, true, "Cancel the task (destructive)"));
	}

	private List<AllowedAction> failedActions(TaskRecord task, Stage stage,
			ProgressState state, DeliveryFailureClass failureClass,
			FailureDiagnosis diagnosis, DeliveryEntities e) {
		boolean recoverable = state == ProgressState.FAILED_RECOVERABLE;
		boolean pushTimeout = diagnosis != null
			&& CODE_PUSH_TIMEOUT.equals(diagnosis.code());
		List<AllowedAction> actions = new ArrayList<>();
		actions.add(action(RecoveryActionType.VIEW_DETAILS, true,
			"Inspect the failure diagnosis"));
		actions.add(action(RecoveryActionType.REFRESH, true, "Re-read the projection"));
		if (recoverable) {
			// §九：具体 retry 优先于 generic RESUME；RESUME 只在无具体动作时兜底
			if (stage == Stage.REMOTE_PUSH || pushTimeout) {
				actions.add(action(RecoveryActionType.RETRY_PUSH, true,
					"Retry the remote push; commit/validation/change are reused"));
			} else if (stage == Stage.VALIDATION) {
				actions.add(action(RecoveryActionType.RETRY_VALIDATION, true,
					"Retry validation via delivery authority (new run, old run preserved)"));
			} else if (stage == Stage.COMMIT) {
				actions.add(action(RecoveryActionType.RETRY_COMMIT, false,
					"RETRY_COMMIT not implemented in V1-D (use RESUME)"));
				actions.add(action(RecoveryActionType.RESUME, true,
					"Resume delivery from the commit stage"));
			} else if (stage == Stage.PULL_REQUEST) {
				actions.add(action(RecoveryActionType.RETRY_PR, false,
					"RETRY_PR not implemented in V1-D (use RESUME)"));
				actions.add(action(RecoveryActionType.RESUME, true,
					"Resume delivery; PR creation is retried by delivery authority"));
			} else if (stage == Stage.CI) {
				actions.add(action(RecoveryActionType.RECHECK_CI, false,
					"RECHECK_CI not implemented in V1-D (use RESUME)"));
				actions.add(action(RecoveryActionType.RESUME, true,
					"Resume delivery; CI is re-entered by delivery authority"));
			} else {
				actions.add(retryAction(task));
			}
		} else {
			actions.add(action(RecoveryActionType.RESUME, false,
				"Failure class " + failureClass + " — no safe automatic resume"));
			actions.add(action(RecoveryActionType.RETRY, false,
				"Failure class " + failureClass + " — human/fatal, do not auto-retry"));
		}
		boolean canCancel = task.getStatus() != TaskStatus.CANCELLED
			&& task.getStatus() != TaskStatus.REJECTED;
		if (canCancel) {
			actions.add(action(RecoveryActionType.CANCEL, true,
				"Cancel the task (destructive)"));
		}
		return actions;
	}

	private AllowedAction retryAction(TaskRecord task) {
		var eligibility = taskCenterService.retryEligibility(task.getTaskId());
		boolean enabled = eligibility != null && eligibility.eligible();
		String reason = enabled
			? "Retry failed plan step through canonical PlanScheduler"
			: eligibility == null ? "Canonical retry eligibility is unavailable"
				: eligibility.reason();
		return action(RecoveryActionType.RETRY, enabled, reason);
	}

	private List<AllowedAction> terminalActions(TaskRecord task, Stage stage) {
		List<AllowedAction> actions = new ArrayList<>();
		actions.add(action(RecoveryActionType.VIEW_DETAILS, true,
			"Inspect the failure diagnosis"));
		boolean canCancel = task.getStatus() != TaskStatus.CANCELLED
			&& task.getStatus() != TaskStatus.REJECTED;
		if (canCancel) {
			actions.add(action(RecoveryActionType.CANCEL, true,
				"Cancel the task (destructive)"));
		}
		return actions;
	}

	private AllowedAction action(RecoveryActionType type, boolean enabled, String reason) {
		return action(type, enabled, reason, null);
	}

	private AllowedAction action(RecoveryActionType type, boolean enabled, String reason,
			Boolean requiresApprovalOverride) {
		ActionCatalog.ActionSpec spec = actionCatalog.spec(type);
		boolean requiresApproval = requiresApprovalOverride == null
			? spec.requiresApproval() : requiresApprovalOverride;
		// 不变式：未实现的动作绝不能 enabled（V1-A 起的规定，V1-C 强制）
		if (!spec.implemented()) {
			return new AllowedAction(type, false,
				"Not implemented: " + spec.authority(), requiresApproval,
				spec.destructive(), false);
		}
		return new AllowedAction(type, enabled, reason, requiresApproval,
			spec.destructive(), true);
	}

	// ==================== Evidence ====================

	private ProgressEvidence evidence(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker, String externalState) {
		return evidence(task, pipeline, e, blocker, externalState, 0, 0, null,
			ProgressSource.NONE);
	}

	private ProgressEvidence evidence(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker, String externalState,
			int attempt, int maxAttempts) {
		return evidence(task, pipeline, e, blocker, externalState, attempt, maxAttempts,
			null, ProgressSource.NONE);
	}

	private ProgressEvidence evidence(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker, String externalState,
			int attempt, int maxAttempts, String lastErrorOverride) {
		return evidence(task, pipeline, e, blocker, externalState, attempt, maxAttempts,
			lastErrorOverride, ProgressSource.NONE, null);
	}

	private ProgressEvidence evidence(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker, String externalState,
			int attempt, int maxAttempts, String lastErrorOverride, ProgressSource source) {
		return evidence(task, pipeline, e, blocker, externalState, attempt, maxAttempts,
			lastErrorOverride, source, null);
	}

	private ProgressEvidence evidence(TaskRecord task, DeliveryPipeline pipeline,
			DeliveryEntities e, CurrentBlocker blocker, String externalState,
			int attempt, int maxAttempts, String lastErrorOverride, ProgressSource source,
			Instant persistedProgressAt) {
		Instant startedAt = pipeline != null ? pipeline.getCreatedAt() : task.getCreatedAt();
		Instant lastProgress = persistedProgressAt != null ? persistedProgressAt
			: persistedProgressAt(e, source);
		Duration expectedTimeout = pipeline != null
			&& e != null && e.push != null
			&& e.push.getStatus() == RemoteStatus.PUSHING
			? StallPolicy.PUSH_HARD_TIMEOUT : null;
		String lastError = lastErrorOverride != null ? lastErrorOverride
			: (blocker != null && !isBlank(blocker.detail()) ? blocker.detail()
				: (pipeline != null && !isBlank(pipeline.getFailureReason())
					? pipeline.getFailureReason() : task.getErrorMessage()));
		Instant heartbeat = source == ProgressSource.PROCESS ? persistedProgressAt : null;
		return new ProgressEvidence(startedAt, lastProgress, heartbeat, expectedTimeout,
			attempt, maxAttempts, externalState, lastError, source);
	}

	private Instant persistedProgressAt(DeliveryEntities e, ProgressSource source) {
		if (e == null || source == null || source == ProgressSource.NONE) return null;
		if (source == ProgressSource.ENTITY_UPDATE && e.push != null) return e.push.getUpdatedAt();
		if (source == ProgressSource.PROVIDER && e.ciRun != null) return e.ciRun.getLastPolledAt();
		return null;
	}

	// ==================== V1-E：stall 判定（“慢” vs “可能卡” vs “明确失败”） ====================

	/**
	 * 通用 stall 判定（§2/§5）：
	 * - 无 progress 信号或信号源为 NONE        -> RUNNING（不伪造 stall）
	 * - 未超过 soft threshold                 -> RUNNING
	 * - 超过 soft threshold 且无 progress      -> SUSPECTED_STALL（可能慢 ≠ 一定挂，绝不直接 FAILED）
	 * 无粘性：每次投影重算，后续 progress 自动恢复 RUNNING。
	 */
	private ProgressState interpretStall(Stage stage, Instant lastProgressAt,
			Instant now, ProgressSource source) {
		if (lastProgressAt == null || source == null || source == ProgressSource.NONE) {
			return ProgressState.RUNNING;
		}
		Duration soft = stallPolicy.softStall(stage);
		if (soft == null) {
			return ProgressState.RUNNING;
		}
		if (now.isBefore(lastProgressAt.plus(soft))) {
			return ProgressState.RUNNING;
		}
		return ProgressState.SUSPECTED_STALL;
	}

	// ==================== Recovery attempt budget（V1-C §九） ====================

	private record Budget(int attempt, int maxAttempts, boolean exhausted,
			RecoveryActionType primary) {
	}

	/**
	 * 主恢复动作 = allowedActions 中第一个 enabled 的 RETRY_*、RESUME、RETRY。
	 * 预算来源：RecoveryPolicy.entryFor(diagnosis).maxAttempts + RecoveryAttemptRepository
	 * （同 fingerprint+RecoveryAction 的既有 attempt 计数，不创建第二套计数）。
	 */
	private Budget budgetFor(TaskRecord task, FailureDiagnosis diagnosis,
			List<AllowedAction> actions) {
		if (diagnosis == null || isBlank(diagnosis.fingerprint()) || actions == null) {
			return new Budget(0, 0, false, null);
		}
		RecoveryActionType primary = primaryRecoveryAction(actions);
		if (primary == null) {
			return new Budget(0, 0, false, null);
		}
		ActionCatalog.ActionSpec spec = actionCatalog.spec(primary);
		RecoveryAction recoveryAction = spec.recoveryAction();
		if (recoveryAction == null) {
			return new Budget(0, 0, false, null);
		}
		int max = Math.max(1, recoveryPolicy.entryFor(diagnosis).maxAttempts());
		int used = recoveryAttemptRepository.findByFingerprint(task.getTaskId(),
			diagnosis.fingerprint(), recoveryAction).size();
		boolean exhausted = used >= max;
		return new Budget(Math.min(used + 1, max), max, exhausted, primary);
	}

	private static RecoveryActionType primaryRecoveryAction(List<AllowedAction> actions) {
		// 具体 retry 优先于通用 RESUME（它们共享同一 RecoveryAction 预算）
		RecoveryActionType fallback = null;
		for (AllowedAction allowed : actions) {
			if (!allowed.enabled()) {
				continue;
			}
			switch (allowed.action()) {
				case RETRY_PUSH, RETRY_VALIDATION, RETRY_COMMIT, RETRY_PR, RECHECK_CI -> {
					return allowed.action();
				}
				case RETRY, RESUME -> {
					if (fallback == null) {
						fallback = allowed.action();
					}
				}
				default -> {
					// 非恢复动作（WAIT/REFRESH/VIEW_DETAILS/APPROVE/REJECT/CANCEL）跳过
				}
			}
		}
		return fallback;
	}

	/**
	 * 预算耗尽：禁用所有共享同一 RecoveryAction 预算的恢复动作（如 RETRY_PUSH + RESUME
	 * 都映射 RETRY_DELIVERY，一起禁用）+ 明确 reason，UI 不能再点。
	 */
	private List<AllowedAction> applyBudget(List<AllowedAction> actions, Budget budget) {
		if (!budget.exhausted() || budget.primary() == null || actions == null) {
			return actions;
		}
		RecoveryAction budgetedAction = actionCatalog.spec(budget.primary()).recoveryAction();
		List<AllowedAction> result = new ArrayList<>(actions.size());
		for (AllowedAction allowed : actions) {
			RecoveryAction mapped = actionCatalog.spec(allowed.action()).recoveryAction();
			if (mapped != null && mapped == budgetedAction) {
				result.add(new AllowedAction(allowed.action(), false,
					"Recovery attempt budget exhausted (maxAttempts="
						+ budget.maxAttempts() + ")",
					allowed.requiresApproval(), allowed.destructive(), allowed.implemented()));
			} else {
				result.add(allowed);
			}
		}
		return result;
	}

	// ==================== Entity snapshot ====================

	/** 当前 pipeline 绑定的真实实体快照（V1-B：真实 State Snapshot）。 */
	private record DeliveryEntities(
			ChangeSet change,
			ValidationRun validation,
			QualityGateResult gate,
			CommitRecord commit,
			RemotePushApproval approval,
			RemoteBranchRecord push,
			PullRequestRecord pullRequest,
			CiRunRecord ciRun) {

		static DeliveryEntities empty() {
			return new DeliveryEntities(null, null, null, null, null, null, null, null);
		}
	}

	private DeliveryEntities entities(DeliveryPipeline pipeline) {
		ChangeSet change = isBlank(pipeline.getChangeSetId()) ? null
			: changeService.getChange(pipeline.getChangeSetId()).orElse(null);
		ValidationRun validation = isBlank(pipeline.getValidationRunId()) ? null
			: validationService.get(pipeline.getValidationRunId());
		QualityGateResult gate = isBlank(pipeline.getQualityGateId()) ? null
			: safeGate(pipeline.getQualityGateId());
		CommitRecord commit = isBlank(pipeline.getCommitId()) ? null
			: commitService.getCommit(pipeline.getCommitId()).orElse(null);
		RemotePushApproval approval = isBlank(pipeline.getRemotePushApprovalId()) ? null
			: remotePushApprovalRepository.get(pipeline.getRemotePushApprovalId());
		RemoteBranchRecord push = isBlank(pipeline.getRemoteBranchId()) ? null
			: remoteGitService.get(pipeline.getRemoteBranchId()).orElse(null);
		PullRequestRecord pr = isBlank(pipeline.getPullRequestId()) ? null
			: pullRequestService.get(pipeline.getPullRequestId()).orElse(null);
		CiRunRecord ci = isBlank(pipeline.getCiRunId()) ? null
			: ciRepository.get(pipeline.getCiRunId());
		return new DeliveryEntities(change, validation, gate, commit, approval, push, pr, ci);
	}

	private QualityGateResult safeGate(String gateId) {
		try {
			return qualityGateService.get(gateId);
		}
		catch (RuntimeException missing) {
			return null;
		}
	}

	// ==================== Lookups ====================

	private FailureDiagnosis safeDiagnose(String taskId) {
		try {
			return diagnosisService.diagnose(taskId);
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private RemotePushApproval latestApproval(String taskId) {
		List<RemotePushApproval> approvals = remotePushApprovalRepository.getByTask(taskId);
		return approvals == null || approvals.isEmpty() ? null
			: approvals.get(approvals.size() - 1);
	}

	// ==================== Terminal helpers ====================

	private static boolean isTaskCompleted(TaskRecord task) {
		return task.getStatus() == TaskStatus.COMPLETED
			|| task.getStatus() == TaskStatus.SUCCESS;
	}

	private static boolean isTaskFailedTerminal(TaskRecord task) {
		return task.getStatus() == TaskStatus.FAILED
			|| task.getStatus() == TaskStatus.REJECTED
			|| task.getStatus() == TaskStatus.CANCELLED;
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}

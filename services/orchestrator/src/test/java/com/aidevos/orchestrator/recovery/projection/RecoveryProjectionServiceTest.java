package com.aidevos.orchestrator.recovery.projection;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
import com.aidevos.orchestrator.delivery.DeliveryStage;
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
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.plan.run.PlanRunStatus;
import com.aidevos.orchestrator.pr.PullRequestRecord;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.pr.PullRequestStatus;
import com.aidevos.orchestrator.qualitygate.QualityGateDecision;
import com.aidevos.orchestrator.qualitygate.QualityGateResult;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.qualitygate.QualityGateStatus;
import com.aidevos.orchestrator.recovery.RecoveryAction;
import com.aidevos.orchestrator.recovery.RecoveryAttempt;
import com.aidevos.orchestrator.recovery.RecoveryAttempt.AttemptStatus;
import com.aidevos.orchestrator.recovery.RecoveryAttemptRepository;
import com.aidevos.orchestrator.recovery.RecoveryPolicy;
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
import com.aidevos.orchestrator.validation.ValidationCheckType;
import com.aidevos.orchestrator.validation.ValidationRun;
import com.aidevos.orchestrator.validation.ValidationService;
import com.aidevos.orchestrator.validation.ValidationStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V1-B targeted tests（只跑本包，不跑全量）：
 * V1-A 回归 + 10 个真实实体映射场景 + 近期 case regression
 * （CONSUMED + interrupted PUSHING / WAITING_REMOTE_PUSH_APPROVAL /
 *  PUSH_TIMEOUT / CI ACTIVE / CI SUCCESS）。
 */
class RecoveryProjectionServiceTest {

	private static final String TASK_ID = "task-1";

	private final TaskCenterService taskCenterService = mock(TaskCenterService.class);
	private final DeliveryPipelineService deliveryPipelineService =
		mock(DeliveryPipelineService.class);
	private final FailureDiagnosisService diagnosisService =
		mock(FailureDiagnosisService.class);
	private final PlanRunRepository planRunRepository = mock(PlanRunRepository.class);
	private final PlanApprovalService planApprovalService = mock(PlanApprovalService.class);
	private final ValidationService validationService = mock(ValidationService.class);
	private final CiRepository ciRepository = mock(CiRepository.class);
	private final RemotePushApprovalRepository approvalRepository =
		mock(RemotePushApprovalRepository.class);
	private final ChangeService changeService = mock(ChangeService.class);
	private final CommitService commitService = mock(CommitService.class);
	private final QualityGateService qualityGateService = mock(QualityGateService.class);
	private final PullRequestService pullRequestService = mock(PullRequestService.class);
	private final RemoteGitService remoteGitService = mock(RemoteGitService.class);
	private final RecoveryAttemptRepository recoveryAttemptRepository =
		mock(RecoveryAttemptRepository.class);
	private final ExecutionRecordQueryService executionRecordQueryService =
		mock(ExecutionRecordQueryService.class);
	private final ExecutionWorkspacePromotionService promotionService =
		mock(ExecutionWorkspacePromotionService.class);
	private final ExecutionAttemptRepository executionAttemptRepository =
		mock(ExecutionAttemptRepository.class);

	private RecoveryProjectionService service;

	@BeforeEach
	void setUp() {
		service = new RecoveryProjectionService(taskCenterService, deliveryPipelineService,
			diagnosisService, planRunRepository, validationService, ciRepository,
			approvalRepository, changeService, commitService, qualityGateService,
			pullRequestService, remoteGitService, new StageCatalog(), new ActionCatalog(),
			new RecoveryPolicy(), recoveryAttemptRepository, executionRecordQueryService,
			promotionService, executionAttemptRepository, new StallPolicy());
		service.setPlanApprovalService(planApprovalService);
		// 默认：审批已 CONSUMED（大多数场景）；需要特定状态的测试单独 stubApproval 覆盖
		when(planApprovalService.get("approval-1")).thenReturn(
			planApproval(ApprovalStatus.CONSUMED));
		when(recoveryAttemptRepository.findByFingerprint(org.mockito.ArgumentMatchers.any(),
			org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of());
		when(taskCenterService.retryEligibility(org.mockito.ArgumentMatchers.anyString()))
			.thenReturn(com.aidevos.orchestrator.plan.schedule.PlanScheduler.RetryEligibility.allowed());
	}

	// ==================== fixtures ====================

	private TaskRecord task(TaskStatus status) {
		return task(status, null);
	}

	private TaskRecord task(TaskStatus status, String planRunId) {
		return task(status, planRunId, "approval-1");
	}

	private TaskRecord task(TaskStatus status, String planRunId, String approvalId) {
		Instant now = Instant.now();
		return TaskRecord.restore(TASK_ID, "name", "desc", "p-1", "ws-1",
			ExecutionMode.READ_WRITE, status, now.minusSeconds(300), now.minusSeconds(30),
			approvalId, planRunId, null);
	}

	private DeliveryPipeline pipeline() {
		return new DeliveryPipeline(TASK_ID, Instant.now().minusSeconds(300));
	}

	private FailureDiagnosis diagnosis(String code, String stage, boolean retryable) {
		return new FailureDiagnosis(TASK_ID, "DELIVERY", stage, null, code, null, code,
			FailureCategory.DELIVERY, "summary", "root-cause", List.of("stage=" + stage),
			RecommendedAction.RETRY_DELIVERY, retryable, "fp-" + code, Instant.now(),
			false, 1, Instant.now(), Instant.now());
	}

	private RemotePushApproval approval(RemotePushApprovalStatus status) {
		return RemotePushApproval.restore("app-1", TASK_ID, "ws-1", "branch",
			"commit-1", "hash", "origin", "refs/heads/branch",
			Instant.now(), Instant.now(), status);
	}

	private ChangeSet change(ChangeStatus status) {
		ChangeSet change = new ChangeSet("change-1", TASK_ID, "ws-1", "p-1", "exec-1",
			"branch", "diff", "stat", 1, 2, 0, 1, 1, 0, Instant.now().minusSeconds(600));
		if (status == ChangeStatus.REVIEWING) {
			change.markReviewing();
		} else if (status == ChangeStatus.APPROVED) {
			change.markReviewing();
			change.markApproved("tester");
		} else if (status == ChangeStatus.COMMITTED) {
			change.markReviewing();
			change.markApproved("tester");
			change.markCommitted();
		}
		return change;
	}

	private ValidationRun validation(ValidationStatus status) {
		ValidationRun run = new ValidationRun("v-1", TASK_ID, "p-1", "ws-1", null, "exec-1");
		run.setStatus(status);
		run.setStartedAt(Instant.now().minusSeconds(120));
		if (status == ValidationStatus.SUCCESS) {
			run.setCompletedAt(Instant.now().minusSeconds(60));
		}
		return run;
	}

	private ValidationRun failedValidationWithStructuredCheck() {
		ValidationRun run = validation(ValidationStatus.FAILED);
		ValidationCheck check = new ValidationCheck("chk-1",
			ValidationCheckType.BACKEND_TEST, "backend-tests", true, true);
		check.setStatus(ValidationStatus.FAILED);
		Map<String, Object> metadata = new LinkedHashMap<>();
		metadata.put("errorCode", "TEST_FAILED");
		metadata.put("selectedTest", "AppTest.testX");
		metadata.put("exitCode", "1");
		metadata.put("workingDirectory", "/ws/project");
		check.setMetadata(metadata);
		check.setErrorMessage("3 tests failed");
		run.setChecks(List.of(check));
		return run;
	}

	private QualityGateResult gate(QualityGateDecision decision, QualityGateStatus status) {
		QualityGateResult gate = new QualityGateResult();
		gate.setGateResultId("g-1");
		gate.setTaskId(TASK_ID);
		gate.setDecision(decision);
		gate.setStatus(status);
		return gate;
	}

	private CommitRecord commit(CommitStatus status) {
		return CommitRecord.restore("commit-1", "change-1", TASK_ID, "ws-1", "branch",
			"message", status, status == CommitStatus.SUCCESS ? "abc123" : null,
			Instant.now().minusSeconds(120), Instant.now());
	}

	private RemoteBranchRecord push(RemoteStatus status) {
		RemoteBranchRecord record = new RemoteBranchRecord("remote-1", TASK_ID, "ws-1",
			"commit-1", "branch", "origin", "git@github.com:x/y.git",
			Instant.now().minusSeconds(60));
		if (status == RemoteStatus.PUSHING) {
			record.markPushing();
		} else if (status == RemoteStatus.SUCCESS) {
			record.markPushing();
			record.markSuccess();
		} else if (status == RemoteStatus.FAILED) {
			record.markPushing();
			record.markFailed();
		}
		return record;
	}

	private PullRequestRecord pr(PullRequestStatus status) {
		return PullRequestRecord.restore("pr-1", TASK_ID, "commit-1", "remote-1",
			"branch", "main", "title", "desc", "https://github.com/x/y/pull/1",
			Instant.now().minusSeconds(30), status, "ext-1", Instant.now());
	}

	private CiRunRecord ci(CiStatus status) {
		CiRunRecord run = new CiRunRecord("ci-1", TASK_ID, "pr-1", "github", "branch",
			"hash", Instant.now().minusSeconds(60));
		if (status == CiStatus.RUNNING) {
			run.markRunning();
		} else if (status == CiStatus.SUCCESS) {
			run.markRunning();
			run.markSuccess();
		} else if (status == CiStatus.FAILED) {
			run.markRunning();
			run.markFailed();
		}
		return run;
	}

	// ---- V1-D 前半段 fixtures ----

	private PlanApprovalRequest planApproval(ApprovalStatus status) {
		return planApproval(status, TASK_ID);
	}

	private PlanApprovalRequest planApproval(ApprovalStatus status, String requestId) {
		return PlanApprovalRequest.restore("approval-1", requestId,
			plan(), "hash-1", null, status, status, null, null, null);
	}

	private com.aidevos.orchestrator.plan.Plan plan() {
		return new com.aidevos.orchestrator.plan.Plan("plan-1", 1, "goal",
			com.aidevos.orchestrator.plan.PlanStatus.DRAFT, List.of(),
			List.of(), null, Instant.now());
	}

	private void stubApproval(PlanApprovalRequest approval) {
		when(planApprovalService.get("approval-1")).thenReturn(approval);
	}

	private void stubNoApproval() {
		when(planApprovalService.get("approval-1")).thenReturn(null);
	}

	private PlanRun planRun(PlanRunStatus status) {
		PlanRun run = mock(PlanRun.class);
		when(run.getStatus()).thenReturn(status);
		when(run.getError()).thenReturn(status == PlanRunStatus.FAILED ? "plan exploded" : null);
		return run;
	}

	private ExecutionRecordSummary summary(String id) {
		return new ExecutionRecordSummary(id, TASK_ID, "agent", "status", "message");
	}

	private ExecutionRecordDetail executionDetail(String status, String errorCode,
			String errorMessage) {
		return new ExecutionRecordDetail("exec-1", TASK_ID, "agent", "executor", status,
			"message", "output", null, List.of(), "exec-1", "job-1", "pr-1", "step-1",
			"attempt-1", "/ws/execution", "sandbox", null, "branch", "before", "after",
			1, null, null, null, null, null, errorCode, errorMessage, "CODING", null,
			Instant.now().minusSeconds(120), Instant.now());
	}

	private void stubExecution(ExecutionRecordDetail detail) {
		ExecutionRecordSummary latest = summary("exec-1");
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of(latest));
		when(executionRecordQueryService.get("exec-1"))
			.thenReturn(detail == null ? Optional.empty() : Optional.of(detail));
	}

	private ExecutionWorkspace workspace(ExecutionWorkspaceStatus status) {
		ExecutionWorkspace workspace = mock(ExecutionWorkspace.class);
		when(workspace.getId()).thenReturn("ws-exec-1");
		when(workspace.getStatus()).thenReturn(status);
		when(workspace.getPromotionReason()).thenReturn(null);
		when(workspace.getPromotionErrorCode()).thenReturn(null);
		return workspace;
	}

	private ExecutionWorkspaceReview review(boolean complete, String... reasons) {
		ExecutionWorkspaceReview review = new ExecutionWorkspaceReview();
		review.setCompleteness(complete ? "COMPLETE" : "INCOMPLETE");
		review.setIncompleteReasons(List.of(reasons));
		return review;
	}

	private void stubPreDelivery(PlanRun planRun, ExecutionRecordDetail execution,
			ExecutionWorkspace workspace, ExecutionWorkspaceReview review) {
		when(planRunRepository.get("pr-1")).thenReturn(planRun);
		if (execution == null) {
			when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		} else {
			stubExecution(execution);
		}
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(workspace);
		if (workspace != null && review != null) {
			when(promotionService.review(TASK_ID)).thenReturn(review);
		}
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());
	}

	private AllowedAction find(List<AllowedAction> actions, RecoveryActionType type) {
		return actions.stream()
			.filter(a -> a.action() == type)
			.findFirst().orElse(null);
	}

	private void stubTask(TaskRecord task) {
		when(taskCenterService.getTaskReadOnly(TASK_ID)).thenReturn(Optional.of(task));
	}

	@Test
	void repeatedProjectionIsStrictlyReadOnlyForHistoricalFailedTask() {
		Instant persisted = Instant.parse("2026-09-01T15:45:55Z");
		TaskRecord task = TaskRecord.restore(TASK_ID, "historical", null, "p-1", "ws-1",
			ExecutionMode.READ_ONLY, TaskStatus.FAILED,
			Instant.parse("2026-09-01T15:00:00Z"), persisted, null, null, "terminal failure");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		service.getProjection(TASK_ID);
		service.getProjection(TASK_ID);

		assertEquals(persisted, task.getUpdatedAt());
		assertEquals(TaskStatus.FAILED, task.getStatus());
		verify(taskCenterService, never()).getTask(TASK_ID);
	}

	// ==================== V1-A 回归 1：RUNNING 不误判 ====================

	@Test
	void normalRunningTaskIsNotMisjudgedAsBlockerOrStall() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.COMMITTING);
		pipeline.bindCommit("commit-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(commitService.getCommit("commit-1"))
			.thenReturn(Optional.of(commit(CommitStatus.PENDING)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"正常 RUNNING 不允许被误判为 stall/blocker/failed");
		assertNull(projection.blocker());
		assertEquals(Stage.COMMIT, projection.currentStage());
		for (RecoveryActionType retry : List.of(RecoveryActionType.RETRY,
				RecoveryActionType.RETRY_PUSH, RecoveryActionType.RETRY_VALIDATION,
				RecoveryActionType.RESUME)) {
			AllowedAction action = find(projection.allowedActions(), retry);
			assertTrue(action == null || !action.enabled(),
				"RUNNING 状态不允许启用 " + retry);
		}
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
	}

	// ==================== V1-A 回归 2：WAITING_APPROVAL ====================

	@Test
	void waitingApprovalProjectsHumanGateActions() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.WAITING_REMOTE_PUSH_APPROVAL);
		pipeline.bindApproval("app-1");
		pipeline.markWaitingApproval();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(approvalRepository.get("app-1")).thenReturn(approval(RemotePushApprovalStatus.PENDING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertNull(projection.blocker(), "正常人工 gate 不是 blocker");
		assertEquals(Stage.REMOTE_PUSH, projection.currentStage());
		AllowedAction approve = find(projection.allowedActions(),
			RecoveryActionType.APPROVE_REMOTE_PUSH);
		AllowedAction reject = find(projection.allowedActions(), RecoveryActionType.REJECT);
		assertTrue(approve.enabled() && approve.implemented(),
			"WAITING_HUMAN 必须提供已实现的 APPROVE_REMOTE_PUSH");
		assertTrue(reject.enabled() && reject.implemented(),
			"WAITING_HUMAN 必须提供已实现的 REJECT");
	}

	// ==================== V1-A 回归 3 / 新测试 6：PUSH_TIMEOUT（完整实体链） ====================

	@Test
	void pushTimeoutProjectsRecoverableRetry() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindChangeSet("change-1");
		pipeline.bindExecutionWorkspace("ws-1");
		pipeline.bindValidation("v-1");
		pipeline.bindQualityGate("g-1");
		pipeline.bindCommit("commit-1");
		pipeline.bindApproval("app-1");
		pipeline.bindPush("remote-1");
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Remote push failed: git push origin task-1 Command timed out after 60 seconds");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(changeService.getChange("change-1")).thenReturn(Optional.of(change(ChangeStatus.COMMITTED)));
		when(validationService.get("v-1")).thenReturn(validation(ValidationStatus.SUCCESS));
		when(qualityGateService.get("g-1")).thenReturn(gate(QualityGateDecision.PASS, QualityGateStatus.APPROVED));
		when(commitService.getCommit("commit-1")).thenReturn(Optional.of(commit(CommitStatus.SUCCESS)));
		when(approvalRepository.get("app-1")).thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(remoteGitService.get("remote-1")).thenReturn(Optional.of(push(RemoteStatus.FAILED)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(diagnosis("PUSH_TIMEOUT", "Push", true));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.FAILED_RECOVERABLE, projection.progressState());
		assertEquals("PUSH_TIMEOUT", projection.blocker().code());
		assertTrue(projection.blocker().retryable());
		assertEquals(Stage.REMOTE_PUSH, projection.currentStage());
		AllowedAction retryPush = find(projection.allowedActions(), RecoveryActionType.RETRY_PUSH);
		assertTrue(retryPush.enabled() && retryPush.implemented(),
			"PUSH_TIMEOUT 必须投影可执行的 RETRY_PUSH");
		// §九：具体 retry 优先于 generic RESUME——RETRY_PUSH 存在时不再显示 RESUME
		assertNull(find(projection.allowedActions(), RecoveryActionType.RESUME),
			"具体 RETRY_PUSH 存在时 generic RESUME 必须隐藏");
		// §十：resumeFrom=REMOTE_PUSH；completedStages=[CHANGE, VALIDATION, QUALITY_GATE, COMMIT]
		assertEquals(Stage.REMOTE_PUSH, projection.recoveryPoint().resumeFrom());
		assertEquals(List.of(Stage.PLANNING, Stage.PLAN_APPROVAL, Stage.PROMOTION, Stage.CHANGE,
			Stage.VALIDATION, Stage.QUALITY_GATE, Stage.COMMIT),
			projection.recoveryPoint().completedStages(),
			"已持久化成功的实体必须标记为 preserved/reused");
		assertEquals(List.of(Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI),
			projection.recoveryPoint().willRerunStages(),
			"willRerunStages 表达失败点起的延续链，不重跑已成功阶段");
	}

	/** DELIVERY-STAGE-BOUNDARY-V1：LOCAL_ONLY COMPLETE → 远程阶段投影 SKIPPED，Commit 保持 COMPLETED。 */
	@Test
	void localOnlyCompletedPipelineProjectsSkippedRemoteStages() {
		TaskRecord task = task(TaskStatus.SUCCESS);
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindChangeSet("change-1");
		pipeline.bindCommit("commit-1");
		pipeline.markSkipped(DeliveryStage.PUSHING, DeliveryStage.CREATING_PR,
			DeliveryStage.CI_CHECKING);
		pipeline.markComplete();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(commitService.getCommit("commit-1"))
			.thenReturn(Optional.of(commit(CommitStatus.SUCCESS)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.COMPLETED, projection.progressState());
		assertTrue(projection.recoveryPoint().skippedStages().containsAll(
			List.of(Stage.REMOTE_PUSH, Stage.PULL_REQUEST, Stage.CI)),
			"LOCAL_ONLY 的远程阶段必须投影为 SKIPPED");
		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.COMMIT),
			"CommitRecord SUCCESS 永远显示 Commit COMPLETED");
		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.REMOTE_PUSH),
			"SKIPPED 不得伪装为 COMPLETED");
	}

	// ==================== FAILURE-DIAGNOSTICS-V1：blocker 携带错误码/恢复动作/时间 ====================

	@Test
	void blockerCarriesErrorCodeRecoveryActionAndOccurredAt() {
		when(taskCenterService.getTaskReadOnly(TASK_ID))
			.thenReturn(Optional.of(failedTask()));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Code Generation", "step-1", "INVALID_CODE_CHANGE_PROPOSAL", null,
			"INVALID_CODE_CHANGE_PROPOSAL", FailureCategory.TOOL,
			"Model output is not a valid CodeChangeProposal",
			"proposal is not valid JSON: Unexpected character ('<')",
			List.of("errorCode=INVALID_CODE_CHANGE_PROPOSAL"), RecommendedAction.RETRY, true,
			"fp", Instant.now(), false, 1, null, null));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		CurrentBlocker blocker = projection.blocker();
		assertNotNull(blocker);
		assertEquals("INVALID_CODE_CHANGE_PROPOSAL", blocker.errorCode(),
			"blocker 必须携带原始错误码");
		assertNotNull(blocker.recoveryAction(), "blocker 必须携带确定性恢复动作");
		assertTrue(blocker.recoveryAction().contains("CodeChangeProposal"),
			"INVALID_CODE_CHANGE_PROPOSAL 应给出 Proposal 修订建议: " + blocker.recoveryAction());
		assertNull(blocker.occurredAt(), "诊断查询时间不得伪装为失败发生时间");
		assertTrue(blocker.detail().contains("Unexpected character ('<'"),
			"blocker.detail 必须透传真实 rootCause");
	}

	/** STRUCTURED-GENERATION-CREDENTIAL-CLOSED-LOOP-V1：认证失败 recoveryAction 指向凭据引用。 */
	@Test
	void providerAuthenticationFailureRecoveryActionPointsToCredentialReference() {
		when(taskCenterService.getTaskReadOnly(TASK_ID))
			.thenReturn(Optional.of(failedTask()));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Code Generation", "step-1", "STRUCTURED_GENERATION_FAILED", null,
			"PROVIDER_AUTHENTICATION_FAILED", FailureCategory.CONFIGURATION,
			"AI provider authentication failed",
			"The configured AI provider credentials were rejected by the provider "
				+ "(missing/invalid credential reference or HTTP 401/403).",
			List.of("errorCode=STRUCTURED_GENERATION_FAILED"),
			RecommendedAction.FIX_CONFIGURATION, true, "fp", Instant.now(), false, 1,
			null, null));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		CurrentBlocker blocker = projection.blocker();
		assertNotNull(blocker);
		assertEquals("PROVIDER_AUTHENTICATION_FAILED", blocker.code(),
			"主诊断码必须展示具体认证错误");
		assertEquals("STRUCTURED_GENERATION_FAILED", blocker.errorCode(),
			"原始错误码保留 STRUCTURED_GENERATION_FAILED");
		assertNotNull(blocker.recoveryAction());
		assertTrue(blocker.recoveryAction().contains("凭据引用"),
			"认证失败必须提示检查 Provider 凭据引用: " + blocker.recoveryAction());
		assertFalse(blocker.recoveryAction().contains("sk-"),
			"recoveryAction 不得泄露密钥");
	}

	/** FAILURE-DIAGNOSTICS-V1：诊断优先于 Workspace 实体投影——workspace FAILED 不得覆盖更具体的执行诊断。 */
	@Test
	void diagnosisTakesPriorityOverWorkspaceFailedProjection() {
		stubPreDelivery(planRun(PlanRunStatus.FAILED),
			executionDetail("FAILED", "INVALID_CODE_CHANGE_PROPOSAL", "proposal is not valid JSON"),
			workspace(ExecutionWorkspaceStatus.FAILED), null);
		when(taskCenterService.getTaskReadOnly(TASK_ID))
			.thenReturn(Optional.of(task(TaskStatus.RUNNING)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Code Generation", "step-1", "INVALID_CODE_CHANGE_PROPOSAL", null,
			"INVALID_CODE_CHANGE_PROPOSAL", FailureCategory.TOOL,
			"Model output is not a valid CodeChangeProposal",
			"proposal is not valid JSON: Unexpected character ('<')",
			List.of(), RecommendedAction.RETRY, true, "fp", Instant.now(), false, 1, null, null));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.CODE_GENERATION, projection.currentStage(),
			"主投影阶段必须来自诊断（Code Generation），而非 Workspace 状态");
		CurrentBlocker blocker = projection.blocker();
		assertNotNull(blocker);
		assertEquals("INVALID_CODE_CHANGE_PROPOSAL", blocker.code());
		assertEquals("INVALID_CODE_CHANGE_PROPOSAL", blocker.errorCode());
		assertEquals("proposal is not valid JSON: Unexpected character ('<')", blocker.detail());
		assertNotNull(blocker.recoveryAction());
		assertNull(blocker.occurredAt(), "缺少持久化失败事件时间时必须返回 null");
		assertFalse("WORKSPACE_FAILED".equals(blocker.code()),
			"Workspace FAILED 实体状态不得覆盖诊断 blocker");
	}

	/** FAILURE-DIAGNOSTICS-V1：真实 Workspace 准备失败 → 主投影显示 Workspace / WORKSPACE_PREPARATION_FAILED。 */
	@Test
	void workspacePreparationDiagnosisProjectsWorkspaceStage() {
		stubPreDelivery(planRun(PlanRunStatus.FAILED),
			executionDetail("FAILED", "WORKSPACE_PREPARATION_FAILED", "git worktree add failed"),
			workspace(ExecutionWorkspaceStatus.FAILED), null);
		when(taskCenterService.getTaskReadOnly(TASK_ID))
			.thenReturn(Optional.of(task(TaskStatus.RUNNING)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Workspace Preparation", "step-1", "WORKSPACE_PREPARATION_FAILED",
			null, "WORKSPACE_PREPARATION_FAILED", FailureCategory.TOOL,
			"Isolated workspace preparation failed",
			"git worktree add failed: cannot create worktree",
			List.of(), RecommendedAction.RETRY, true, "fp", Instant.now(), false, 1, null, null));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.WORKSPACE_PREPARATION, projection.currentStage(),
			"Workspace 准备失败必须投影到 WORKSPACE_PREPARATION 阶段");
		assertEquals("WORKSPACE_PREPARATION_FAILED", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("git worktree add failed"),
			"真实 Workspace 失败必须透传 Git 原始错误");
	}

	private TaskRecord failedTask() {
		TaskRecord task = new TaskRecord(TASK_ID, "name", "description");
		task.markFailed("TASK_FAILED");
		return task;
	}

	// ==================== V1-A 回归 4：未实现 action ====================

	@Test
	void unimplementedActionsAreDisabledAndNotImplemented() {
		// 4a. CI 等待：RECHECK_CI 未实现
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline ciPipeline = pipeline();
		ciPipeline.advanceTo(DeliveryStage.CI_CHECKING);
		ciPipeline.bindPullRequest("pr-1");
		ciPipeline.bindCiRun("ci-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(ciPipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.RUNNING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection ciProjection = service.getProjection(TASK_ID);
		assertEquals(ProgressState.WAITING_EXTERNAL, ciProjection.progressState());
		AllowedAction recheck = find(ciProjection.allowedActions(), RecoveryActionType.RECHECK_CI);
		assertFalse(recheck.implemented(), "V1-C 未实现 RECHECK_CI");
		assertFalse(recheck.enabled(), "未实现 action 不允许 enabled");
		assertTrue(find(ciProjection.allowedActions(), RecoveryActionType.WAIT).implemented(),
			"V1-C 起 WAIT 是已接通的 no-op action");

		// 4b. COMMIT 失败：RETRY_COMMIT 未实现
		DeliveryPipeline commitPipeline = pipeline();
		commitPipeline.bindCommit("commit-1");
		commitPipeline.markFailed(DeliveryFailureClass.RECOVERABLE, "Commit failed: x");
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(commitPipeline);
		when(commitService.getCommit("commit-1")).thenReturn(Optional.of(commit(CommitStatus.FAILED)));
		when(diagnosisService.diagnose(TASK_ID))
			.thenReturn(diagnosis("DELIVERY_STAGE_FAILED", "Commit", true));

		RecoveryProjection commitProjection = service.getProjection(TASK_ID);
		assertEquals(Stage.COMMIT, commitProjection.currentStage());
		AllowedAction retryCommit = find(commitProjection.allowedActions(), RecoveryActionType.RETRY_COMMIT);
		assertFalse(retryCommit.implemented());
		assertFalse(retryCommit.enabled());
	}

	// ==================== V1-A 回归 5：COMPLETE ====================

	@Test
	void completedTaskReturnsCompletedWithNoRecoveryActions() {
		TaskRecord task = task(TaskStatus.COMPLETED);
		DeliveryPipeline pipeline = pipeline();
		pipeline.markComplete();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.COMPLETED, projection.progressState());
		assertEquals(Stage.COMPLETE, projection.currentStage());
		assertNull(projection.blocker());
		assertTrue(projection.allowedActions().isEmpty(), "COMPLETED 必须无恢复动作");
	}

	// ==================== 新测试 9（V1-C §九）：预算耗尽禁用 Retry ====================

	@Test
	void exhaustedBudgetDisablesRetryAction() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindApproval("app-1");
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Remote push failed: git push origin task-1 Command timed out after 60 seconds");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(diagnosisService.diagnose(TASK_ID))
			.thenReturn(diagnosis("PUSH_TIMEOUT", "Push", true));
		// PUSH_TIMEOUT -> policy RETRY_DELIVERY maxAttempts=1；已有 1 次 attempt -> 预算耗尽
		when(recoveryAttemptRepository.findByFingerprint(TASK_ID, "fp-PUSH_TIMEOUT",
			RecoveryAction.RETRY_DELIVERY)).thenReturn(List.of(recoveryAttempt()));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		AllowedAction retryPush = find(projection.allowedActions(), RecoveryActionType.RETRY_PUSH);
		assertFalse(retryPush.enabled(), "预算耗尽后不允许继续点 Retry");
		assertTrue(retryPush.reason().contains("Recovery attempt budget exhausted"),
			retryPush.reason());
		assertEquals(1, projection.progressEvidence().attempt());
		assertEquals(1, projection.progressEvidence().maxAttempts());
	}

	private RecoveryAttempt recoveryAttempt() {
		return new RecoveryAttempt("recovery-1", TASK_ID, "fp-PUSH_TIMEOUT",
			RecoveryAction.RETRY_DELIVERY, TASK_ID, 1, 1, true,
			AttemptStatus.FAILED, Instant.now().minusSeconds(120), Instant.now(),
			"FAILED", "previous retry failed", 5);
	}

	// ==================== V1-A 回归 6：fail-closed ====================

	@Test
	void missingTaskFailsClosed() {
		when(taskCenterService.getTaskReadOnly(TASK_ID)).thenReturn(Optional.empty());

		RecoveryProjectionException exception = assertThrows(
			RecoveryProjectionException.class, () -> service.getProjection(TASK_ID));

		assertEquals("TASK_NOT_FOUND", exception.getCode());
	}

	@Test
	void conflictingTerminalStateFailsClosed() {
		TaskRecord task = task(TaskStatus.COMPLETED);
		DeliveryPipeline pipeline = pipeline();
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE, "boom");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState(),
			"§十二：数据不一致 -> BLOCKED，fail-closed");
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		// WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1：只允许只读探查与人工取消
		assertEquals(3, projection.allowedActions().size());
		assertEquals(RecoveryActionType.VIEW_DETAILS,
			projection.allowedActions().get(0).action());
		assertTrue(projection.allowedActions().get(0).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.CANCEL).enabled());
	}

	// ==================== WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1 ====================

	/** PlanRun 存在（approval 已 CONSUMED）即 PLAN_APPROVAL 完成——即使 PlanRun FAILED。 */
	@Test
	void consumedApprovalRemainsCompletedWhenPlanRunFailed() {
		// completedProjection 场景：任务已终态，PlanRun 存在但执行失败（approval 早已消费）。
		TaskRecord task = task(TaskStatus.COMPLETED, "pr-1");
		stubTask(task);
		ExecutionWorkspace workspace = new ExecutionWorkspace("ws-exec", TASK_ID, "p-1",
			"w-1", "/src", "/exec", "git-worktree", ExecutionWorkspaceStatus.READY,
			"base", Instant.now(), Instant.now());
		stubPreDelivery(planRun(PlanRunStatus.FAILED), executionDetail("SUCCESS", null, null),
			workspace, review(true));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		RecoveryPoint point = projection.recoveryPoint();
		assertTrue(point.completedStages().contains(Stage.PLANNING),
			"PLANNING 必须 completed（planRun 存在）");
		assertTrue(point.completedStages().contains(Stage.PLAN_APPROVAL),
			"PLAN_APPROVAL 必须 completed（approval 已消费，PlanRun 存在）——"
			+ "修复前误用 PlanRun.status==SUCCESS 导致 NOT_STARTED 投影错误");
	}

	/** READ_WRITE Workspace 先于 Approval（PlanRun 缺失）准备 → STATE_INCONSISTENCY。 */
	@Test
	void workspaceBeforeApprovalProjectsStateInconsistency() {
		TaskRecord task = task(TaskStatus.PLANNING);
		stubTask(task);
		ExecutionWorkspace workspace = new ExecutionWorkspace("ws-exec", TASK_ID, "p-1",
			"w-1", "/src", "/exec", "git-worktree", ExecutionWorkspaceStatus.READY,
			"base", Instant.now(), Instant.now());
		// planRun 缺失（approval 未发生）但 workspace 已 READY → 非法组合
		stubNoApproval();
		when(planRunRepository.get("pr-1")).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(workspace);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("approval missing"),
			"conflicting evidence 必须明确，实际=" + projection.blocker().detail());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.VIEW_DETAILS).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.CANCEL).enabled());
		assertEquals(null, find(projection.allowedActions(), RecoveryActionType.RETRY),
			"STATE_INCONSISTENCY 时禁止 Retry/Resume");
	}

	// ==================== WORKFLOW-TIMELINE V2：审批 Authority 映射 ====================

	/** 1. Approval PENDING → PLAN_APPROVAL WAITING_HUMAN（不在 completedStages）。 */
	@Test
	void pendingApprovalProjectsWaitingHuman() {
		TaskRecord task = task(TaskStatus.PLANNING);
		stubTask(task);
		stubApproval(planApproval(ApprovalStatus.PENDING));
		when(planRunRepository.get("pr-1")).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(null);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.PLAN_APPROVAL, projection.currentStage());
		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.APPROVE_PLAN).enabled());
		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.PLAN_APPROVAL),
			"PENDING 不得投影 COMPLETED");
	}

	/** 3. Approval REJECTED → PLAN_APPROVAL FAILED_TERMINAL。 */
	@Test
	void rejectedApprovalProjectsFailed() {
		TaskRecord task = task(TaskStatus.PLANNING);
		stubTask(task);
		stubApproval(planApproval(ApprovalStatus.REJECTED));
		when(planRunRepository.get("pr-1")).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(null);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.PLAN_APPROVAL, projection.currentStage());
		assertEquals(ProgressState.FAILED_TERMINAL, projection.progressState());
		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.PLAN_APPROVAL));
	}

	/** 4. 无审批记录 + 无下游实体 → PLAN_APPROVAL NOT_STARTED（completedStages 不含）。 */
	@Test
	void missingApprovalWithoutDownstreamStaysNotStarted() {
		TaskRecord task = task(TaskStatus.PLANNING);
		stubTask(task);
		stubNoApproval();
		when(planRunRepository.get("pr-1")).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(null);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.PLAN_APPROVAL));
		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.PLANNING));
	}

	/** 5. 无审批记录 + PlanRun 存在 → STATE_INCONSISTENCY（不得用下游反推上游）。 */
	@Test
	void missingApprovalWithPlanRunProjectsInconsistency() {
		TaskRecord task = task(TaskStatus.RUNNING, "pr-1");
		stubTask(task);
		stubNoApproval();
		stubPreDelivery(planRun(PlanRunStatus.RUNNING), null, null, null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("approval record missing"));
	}

	/** 6. Approval PENDING + Workspace READY → STATE_INCONSISTENCY。 */
	@Test
	void pendingApprovalWithWorkspaceProjectsInconsistency() {
		TaskRecord task = task(TaskStatus.PLANNING);
		stubTask(task);
		stubApproval(planApproval(ApprovalStatus.PENDING));
		ExecutionWorkspace workspace = new ExecutionWorkspace("ws-exec", TASK_ID, "p-1",
			"w-1", "/src", "/exec", "git-worktree", ExecutionWorkspaceStatus.READY,
			"base", Instant.now(), Instant.now());
		when(planRunRepository.get("pr-1")).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(workspace);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("approval=PENDING"));
	}

	/** 7. Approval REJECTED + Execution 存在 → STATE_INCONSISTENCY。 */
	@Test
	void rejectedApprovalWithExecutionProjectsInconsistency() {
		TaskRecord task = task(TaskStatus.RUNNING, "pr-1");
		stubTask(task);
		stubApproval(planApproval(ApprovalStatus.REJECTED));
		stubPreDelivery(planRun(PlanRunStatus.RUNNING),
			executionDetail("FAILED", "CODE", "boom"), null, null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("approval=REJECTED"));
	}

	/** 8. 历史审批（requestId != taskId）误连当前 Task → STATE_INCONSISTENCY。 */
	@Test
	void historicalApprovalMismatchProjectsInconsistency() {
		TaskRecord task = task(TaskStatus.RUNNING, "pr-1");
		stubTask(task);
		stubApproval(planApproval(ApprovalStatus.CONSUMED, "other-task"));
		stubPreDelivery(planRun(PlanRunStatus.RUNNING), null, null, null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("does not match task"));
	}

	// ==================== 新测试 1：VALIDATION 结构化 blocker ====================

	@Test
	void validationFailedProjectsStructuredBlocker() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.VALIDATING);
		pipeline.bindValidation("v-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(validationService.get("v-1")).thenReturn(failedValidationWithStructuredCheck());
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.VALIDATION, projection.currentStage());
		assertEquals(ProgressState.FAILED_RECOVERABLE, projection.progressState());
		assertEquals("VALIDATION_FAILED", projection.blocker().code(),
			"不能把 Validation FAIL 简化为 DELIVERY_FAILED");
		assertEquals(FailureCategory.VALIDATION, projection.blocker().category());
		String detail = projection.blocker().detail();
		assertTrue(detail.contains("failedCheck=backend-tests"), detail);
		assertTrue(detail.contains("errorCode=TEST_FAILED"), detail);
		assertTrue(detail.contains("selectedTest=AppTest.testX"), detail);
		assertTrue(detail.contains("exitCode=1"), detail);
		assertTrue(detail.contains("workingDirectory=/ws/project"), detail);
		AllowedAction retryValidation = find(projection.allowedActions(),
			RecoveryActionType.RETRY_VALIDATION);
		// V1-D：DeliveryPipelineService.retryValidation 正式 authority 已接通
		assertTrue(retryValidation.enabled() && retryValidation.implemented(),
			"V1-D 起 RETRY_VALIDATION 有安全 authority（解绑 FAILED run + 新 run + rebind）");
		assertTrue(projection.recoveryPoint().willRerunStages().contains(Stage.VALIDATION));
	}

	// ==================== 新测试 2：QUALITY GATE WAITING_HUMAN ====================

	@Test
	void qualityGateWaitingProjectsHumanGate() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.QUALITY_GATE);
		pipeline.bindQualityGate("g-1");
		pipeline.markWaitingApproval();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(qualityGateService.get("g-1"))
			.thenReturn(gate(QualityGateDecision.REQUIRE_APPROVAL, QualityGateStatus.EVALUATED));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertNull(projection.blocker(), "正常 WAITING_APPROVAL 不是 Failure 不是 Stall");
		assertEquals(Stage.QUALITY_GATE, projection.currentStage());
		AllowedAction approve = find(projection.allowedActions(),
			RecoveryActionType.APPROVE_QUALITY_GATE);
		AllowedAction reject = find(projection.allowedActions(), RecoveryActionType.REJECT);
		assertTrue(approve.enabled() && approve.implemented());
		assertTrue(reject.enabled() && reject.implemented());
		assertTrue(approve.requiresApproval(),
			"Quality gate 的 APPROVE_QUALITY_GATE 必须明确 requiresApproval=true（§四）");
		assertTrue(reject.requiresApproval());
		assertFalse(projection.progressState() == ProgressState.SUSPECTED_STALL);
	}

	// ==================== 新测试 3：COMMIT SUCCESS 保留 ====================

	@Test
	void commitSuccessMarkedCompletedAndPreserved() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.COMMITTING);
		pipeline.bindCommit("commit-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(commitService.getCommit("commit-1"))
			.thenReturn(Optional.of(commit(CommitStatus.SUCCESS)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.REMOTE_PUSH, projection.currentStage(),
			"commit SUCCESS -> stage success，推进到 REMOTE_PUSH（审批阶段）");
		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.COMMIT),
			"已有 SUCCESS commit：RecoveryPoint 必须表明 Commit 已保留");
		assertFalse(projection.recoveryPoint().willRerunStages().contains(Stage.COMMIT),
			"Commit 不会重跑");
		assertFalse(projection.progressState() == ProgressState.FAILED_RECOVERABLE
			|| projection.progressState() == ProgressState.FAILED_TERMINAL);
	}

	// ==================== 新测试 4：REMOTE PUSH PENDING 审批（回归 WAITING_REMOTE_PUSH_APPROVAL） ====================

	@Test
	void remotePushPendingApprovalProjectsHumanGate() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.WAITING_REMOTE_PUSH_APPROVAL);
		pipeline.bindApproval("app-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.PENDING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertEquals(Stage.REMOTE_PUSH, projection.currentStage());
		assertTrue(find(projection.allowedActions(),
			RecoveryActionType.APPROVE_REMOTE_PUSH).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REJECT).enabled());
	}

	// ==================== 新测试 5：CONSUMED + PUSHING -> RUNNING（回归 interrupted PUSHING） ====================

	@Test
	void remotePushPushingProjectsRunningNotFailed() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.PUSHING);
		pipeline.bindApproval("app-1");
		pipeline.bindPush("remote-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(remoteGitService.get("remote-1"))
			.thenReturn(Optional.of(push(RemoteStatus.PUSHING)));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"CONSUMED + PUSHING + 未 stale -> RUNNING，不判失败");
		assertNull(projection.blocker());
		assertEquals("PUSHING", projection.progressEvidence().externalState());
		AllowedAction wait = find(projection.allowedActions(), RecoveryActionType.WAIT);
		assertTrue(wait != null && wait.action() == RecoveryActionType.WAIT);
		AllowedAction retryPush = find(projection.allowedActions(), RecoveryActionType.RETRY_PUSH);
		assertTrue(retryPush == null || !retryPush.enabled(),
			"RUNNING 在途 push 不允许启用 RETRY_PUSH");
	}

	// ==================== 新测试 7：CI ACTIVE -> WAITING_EXTERNAL（回归 CI ACTIVE） ====================

	@Test
	void ciRunningProjectsWaitingExternal() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.RUNNING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_EXTERNAL, projection.progressState());
		assertEquals("CI_RUNNING", projection.progressEvidence().externalState());
		// CI ACTIVE：不得显示 Retry
		AllowedAction retry = find(projection.allowedActions(), RecoveryActionType.RETRY);
		assertTrue(retry == null || !retry.enabled(), "CI ACTIVE 不得显示 Retry");
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
		AllowedAction recheck = find(projection.allowedActions(), RecoveryActionType.RECHECK_CI);
		assertFalse(recheck.implemented());
		assertFalse(recheck.enabled());
	}

	// ==================== 新测试 8：CI SUCCESS -> stage success（回归 CI SUCCESS） ====================

	@Test
	void ciSuccessProjectsStageSuccess() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.SUCCESS));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"CI SUCCESS 而 pipeline 尚未 COMPLETE -> RUNNING（stage success，不越权 COMPLETED）");
		assertEquals("CI_SUCCESS", projection.progressEvidence().externalState());
		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.CI),
			"CI 已成功计入 completedStages（不会重跑）");
		assertNull(projection.blocker());
	}

	// ==================== 新测试 9：COMPLETE pipeline ====================

	@Test
	void completePipelineProjectsCompletedWithoutActions() {
		TaskRecord task = task(TaskStatus.CODING); // task 尚未终态，pipeline 已 COMPLETE
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindChangeSet("change-1");
		pipeline.bindValidation("v-1");
		pipeline.bindQualityGate("g-1");
		pipeline.bindCommit("commit-1");
		pipeline.bindPush("remote-1");
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		pipeline.markComplete();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(changeService.getChange("change-1")).thenReturn(Optional.of(change(ChangeStatus.COMMITTED)));
		when(validationService.get("v-1")).thenReturn(validation(ValidationStatus.SUCCESS));
		when(qualityGateService.get("g-1")).thenReturn(gate(QualityGateDecision.PASS, QualityGateStatus.APPROVED));
		when(commitService.getCommit("commit-1")).thenReturn(Optional.of(commit(CommitStatus.SUCCESS)));
		when(remoteGitService.get("remote-1")).thenReturn(Optional.of(push(RemoteStatus.SUCCESS)));
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.SUCCESS));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.COMPLETED, projection.progressState());
		assertEquals(Stage.COMPLETE, projection.currentStage());
		assertNull(projection.blocker());
		assertTrue(projection.allowedActions().isEmpty());
		assertEquals(List.of(Stage.PLANNING, Stage.PLAN_APPROVAL, Stage.PROMOTION, Stage.CHANGE,
			Stage.VALIDATION, Stage.QUALITY_GATE, Stage.COMMIT, Stage.REMOTE_PUSH,
			Stage.PULL_REQUEST, Stage.CI),
			projection.recoveryPoint().completedStages());
	}

	// ==================== 新测试 10：数据不一致 -> STATE_CORRUPTION ====================

	@Test
	void inconsistentStateProjectsStateCorruption() {
		// pipeline COMPLETE 但 CI=FAILED -> 不能假装 COMPLETE
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		pipeline.markComplete();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.FAILED));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState());
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertEquals(3, projection.allowedActions().size());
		assertEquals(RecoveryActionType.VIEW_DETAILS,
			projection.allowedActions().get(0).action());
	}

	// ==================== V1-D 新测试 1：PLANNING ====================

	@Test
	void planningRunningProjectsRunning() {
		TaskRecord task = task(TaskStatus.PLANNING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.DRAFT), null, null, null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.PLANNING, projection.currentStage());
		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"plan 生成中（DRAFT）不是等待也不是失败");
		assertNull(projection.blocker());
		AllowedAction replan = find(projection.allowedActions(), RecoveryActionType.REPLAN);
		assertTrue(replan == null || !replan.implemented(),
			"REPLAN 无安全 authority -> implemented=false（或不出现在 RUNNING 动作列表）");
	}

	// ==================== V1-D 新测试 2：EXECUTION transient -> RETRY ====================

	@Test
	void executionTransientFailureProjectsRetry() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("FAILED", "NETWORK_ERROR", "connection reset"),
			workspace(ExecutionWorkspaceStatus.READY), null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Execution", null, "NETWORK_ERROR", null, "NETWORK_ERROR",
			FailureCategory.UNKNOWN, "network error", "connection reset during fetch",
			List.of(), RecommendedAction.RETRY, true, "fp", Instant.now(), false, 1,
			Instant.now(), Instant.now()));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.EXECUTION, projection.currentStage());
		assertEquals(ProgressState.FAILED_RECOVERABLE, projection.progressState());
		AllowedAction retry = find(projection.allowedActions(), RecoveryActionType.RETRY);
		assertTrue(retry.enabled() && retry.implemented(),
			"transient execution failure 必须提供 RETRY");
		assertEquals(Stage.EXECUTION, projection.recoveryPoint().resumeFrom());
		assertTrue(projection.recoveryPoint().willRerunStages().contains(Stage.VALIDATION),
			"willRerun 覆盖后续主链（不会把 Coding 说成不重跑）");
		assertTrue(projection.progressEvidence().lastError() != null
			&& projection.progressEvidence().lastError().contains("connection reset"));
	}

	@Test
	void executionRetryIsDisabledWhenCanonicalEligibilityDeniesIt() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("FAILED", "NETWORK_ERROR", "connection reset"),
			workspace(ExecutionWorkspaceStatus.READY), null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(new FailureDiagnosis(TASK_ID,
			"EXECUTION", "Execution", null, "NETWORK_ERROR", null, "NETWORK_ERROR",
			FailureCategory.UNKNOWN, "network error", "connection reset", List.of(),
			RecommendedAction.RETRY, true, "fp", Instant.now(), false, 1,
			Instant.now(), Instant.now()));
		when(taskCenterService.retryEligibility(TASK_ID)).thenReturn(
			com.aidevos.orchestrator.plan.schedule.PlanScheduler.RetryEligibility.denied(
				"Execution workspace is not reusable"));

		AllowedAction retry = find(service.getProjection(TASK_ID).allowedActions(),
			RecoveryActionType.RETRY);

		assertNotNull(retry);
		assertFalse(retry.enabled());
		assertEquals("Execution workspace is not reusable", retry.reason());
	}

	// ==================== V1-D 新测试 3：EXECUTION deterministic -> HUMAN_REQUIRED ====================

	@Test
	void deterministicExecutionFailureProjectsHumanRequired() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("FAILED", "CODE_LOGIC_ERROR", "compilation broken"),
			workspace(ExecutionWorkspaceStatus.READY), null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null); // 无诊断 -> deterministic

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.FAILED_TERMINAL, projection.progressState());
		assertEquals("EXECUTION_FAILED", projection.blocker().code());
		assertTrue(projection.blocker().detail().contains("CODE_LOGIC_ERROR"));
		AllowedAction retry = find(projection.allowedActions(), RecoveryActionType.RETRY);
		assertTrue(retry == null || !retry.enabled(),
			"deterministic 失败不允许 RETRY");
		assertNull(projection.recoveryPoint().resumeFrom());
	}

	// ==================== V1-D 新测试 4：COMPLETED workspace -> REVIEW success ====================

	@Test
	void completedWorkspaceProjectsSuccess() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), review(true));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.REVIEW, projection.currentStage());
		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertNull(projection.blocker(), "review gate 不是 Failure");
		AllowedAction promote = find(projection.allowedActions(), RecoveryActionType.PROMOTE);
		assertTrue(promote.enabled() && promote.implemented(),
			"review complete -> PROMOTE 可用（既有 authority）");
		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.EXECUTION));
	}

	// ==================== V1-D 新测试 5：workspace missing -> STATE_CORRUPTION ====================

	@Test
	void missingWorkspaceProjectsStateCorruption() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null), null, null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState(),
			"READ_WRITE execution SUCCESS 但 workspace missing -> fail-closed");
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertEquals(3, projection.allowedActions().size());
	}

	// ==================== RUNTIME-RELIABILITY-V2 测试：execution 未完成时 REVIEW 不得越级 ====================

	@Test
	void reviewNotCompletedBeforeExecutionSuccess() {
		// task-ed2e1243 真实场景：latest execution = WAITING_APPROVAL（非 SUCCESS），
		// review 证据完整 —— REVIEW 仍不得标 Completed（链序：REVIEW 在 EXECUTION 之后）
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.FAILED),
			executionDetail("WAITING_APPROVAL", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), review(true));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.REVIEW),
			"execution 未 SUCCESS 时 REVIEW 不得标 Completed（孤立 review 证据不越级）");
		assertFalse(projection.recoveryPoint().completedStages().contains(Stage.EXECUTION),
			"WAITING_APPROVAL 未完成 EXECUTION");
	}

	// ==================== V1-D 新测试 6：REVIEW incomplete -> WAITING_HUMAN + PROMOTE 禁用 ====================

	@Test
	void reviewWaitingProjectsHumanGate() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED),
			review(false, "EXECUTION_WORKSPACE_MISSING: cannot diff", "untracked files not included"));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState());
		assertNull(projection.blocker(), "不要把 review gate 显示成 Failure");
		AllowedAction promote = find(projection.allowedActions(), RecoveryActionType.PROMOTE);
		assertFalse(promote.enabled(), "review incomplete 时 PROMOTE 禁用");
		assertTrue(promote.reason().contains("EXECUTION_WORKSPACE_MISSING"),
			promote.reason());
		assertTrue(projection.progressEvidence().lastError() != null
			&& projection.progressEvidence().lastError().contains("EXECUTION_WORKSPACE_MISSING"),
			"真实 incomplete reason 必须可见");
	}

	// ==================== V1-D 新测试 7：PROMOTED workspace -> success ====================

	@Test
	void promotedWorkspaceProjectsSuccess() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.PROMOTED), review(true));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.CHANGE, projection.currentStage(),
			"PROMOTED -> 等待 change 产出");
		assertFalse(projection.progressState() == ProgressState.FAILED_RECOVERABLE
			|| projection.progressState() == ProgressState.FAILED_TERMINAL);
		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.PROMOTION));
	}

	@Test
	void committedChangeProjectsPromotionCompletedWhenWorkspaceProjectionDidNotAdvance() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), review(true));
		when(changeService.getChangesByTask(TASK_ID))
			.thenReturn(List.of(change(ChangeStatus.COMMITTED)));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.PROMOTION));
	}

	@Test
	void successfulCommitProjectsPromotionCompletedFromCommitFact() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindChangeSet("change-1");
		pipeline.bindCommit("commit-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), review(true));
		ChangeSet approved = change(ChangeStatus.APPROVED);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of(approved));
		when(changeService.getChange("change-1")).thenReturn(Optional.of(approved));
		when(commitService.getCommit("commit-1"))
			.thenReturn(Optional.of(commit(CommitStatus.SUCCESS)));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertTrue(projection.recoveryPoint().completedStages().contains(Stage.PROMOTION));
	}

	@Test
	void unfinishedChangesDoNotProjectPromotionCompleted() {
		TaskRecord task = task(TaskStatus.CODING, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), review(true));

		for (ChangeStatus status : List.of(ChangeStatus.CREATED, ChangeStatus.REVIEWING,
				ChangeStatus.APPROVED)) {
			when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of(change(status)));
			RecoveryProjection projection = service.getProjection(TASK_ID);
			assertFalse(projection.recoveryPoint().completedStages().contains(Stage.PROMOTION),
				status + " must not imply promotion completion");
		}
	}

	// ==================== V1-D 新测试 11：具体 retry 存在时隐藏 generic RESUME ====================

	@Test
	void genericResumeHiddenWhenSpecificRetryExists() {
		// VALIDATION FAILED：RETRY_VALIDATION 存在 -> RESUME 隐藏
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline validationPipeline = pipeline();
		validationPipeline.bindValidation("v-1");
		validationPipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Validation failed: backend tests");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(validationPipeline);
		when(validationService.get("v-1")).thenReturn(failedValidationWithStructuredCheck());
		when(diagnosisService.diagnose(TASK_ID))
			.thenReturn(diagnosis("VALIDATION_FAILED", "Validation", true));

		RecoveryProjection validationProjection = service.getProjection(TASK_ID);
		assertTrue(find(validationProjection.allowedActions(),
			RecoveryActionType.RETRY_VALIDATION).enabled());
		assertNull(find(validationProjection.allowedActions(), RecoveryActionType.RESUME),
			"RETRY_VALIDATION 存在时 generic RESUME 必须隐藏（§九）");

		// REMOTE_PUSH PUSH_TIMEOUT：RETRY_PUSH 存在 -> RESUME 隐藏
		DeliveryPipeline pushPipeline = pipeline();
		pushPipeline.bindApproval("app-1");
		pushPipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Remote push failed: git push origin task-1 Command timed out after 60 seconds");
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pushPipeline);
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(diagnosisService.diagnose(TASK_ID))
			.thenReturn(diagnosis("PUSH_TIMEOUT", "Push", true));

		RecoveryProjection pushProjection = service.getProjection(TASK_ID);
		assertTrue(find(pushProjection.allowedActions(),
			RecoveryActionType.RETRY_PUSH).enabled());
		assertNull(find(pushProjection.allowedActions(), RecoveryActionType.RESUME),
			"RETRY_PUSH 存在时 generic RESUME 必须隐藏（§九）");
	}

	// ==================== V1-D 新测试 12：前半段数据矛盾 -> STATE_CORRUPTION ====================

	@Test
	void inconsistentPreDeliveryStateProjectsCorruption() {
		// Task SUCCESS 但无 SUCCESS Execution record
		TaskRecord task = task(TaskStatus.SUCCESS);
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		when(executionRecordQueryService.getAll(null, TASK_ID)).thenReturn(List.of());
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(null);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState(),
			"task SUCCESS 但无 execution record -> fail-closed");
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
	}

	// ==================== V1-E fixtures ====================

	private RemoteBranchRecord pushPushingSince(long secondsAgo) {
		Instant updated = Instant.now().minusSeconds(secondsAgo);
		return RemoteBranchRecord.restore("remote-1", TASK_ID, "ws-1", "commit-1",
			"branch", "origin", "url", Instant.now().minusSeconds(600),
			RemoteStatus.PUSHING, updated);
	}

	private DeliveryPipeline pushInFlightPipeline() {
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.PUSHING);
		pipeline.bindApproval("app-1");
		pipeline.bindPush("remote-1");
		return pipeline;
	}

	private void stubPushInFlight(RemoteBranchRecord push) {
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(remoteGitService.get("remote-1")).thenReturn(Optional.of(push));
	}

	// ==================== V1-E 新测试 1：近期 progress -> RUNNING ====================

	@Test
	void runningWithRecentProgressIsRunning() {
		TaskRecord task = task(TaskStatus.CODING);
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pushInFlightPipeline());
		stubPushInFlight(pushPushingSince(10)); // 10s 前有实体更新
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"PUSHING + 10s 前 progress -> RUNNING");
		assertNull(projection.blocker());
	}

	// ==================== V1-E 新测试 2：未达 soft threshold 仍 RUNNING ====================

	@Test
	void runningWithoutProgressBeforeThresholdStillRunning() {
		TaskRecord task = task(TaskStatus.CODING);
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pushInFlightPipeline());
		stubPushInFlight(pushPushingSince(20)); // 20s < 30s soft
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"无 progress 但未达 soft threshold -> 仍 RUNNING");
	}

	// ==================== V1-E 新测试 3：超过 soft threshold -> SUSPECTED_STALL ====================

	@Test
	void runningPastSoftThresholdProjectsSuspectedStall() {
		TaskRecord task = task(TaskStatus.CODING);
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pushInFlightPipeline());
		stubPushInFlight(pushPushingSince(40)); // 40s > 30s soft，无 progress
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.SUSPECTED_STALL, projection.progressState(),
			"超过 soft threshold 且无 progress -> 仅 SUSPECTED_STALL");
		assertEquals("PUSH_STALLED", projection.blocker().code());
		assertFalse(projection.progressState() == ProgressState.FAILED_RECOVERABLE
			|| projection.progressState() == ProgressState.FAILED_TERMINAL,
			"可能慢 ≠ 一定挂：绝不直接 FAILED");
		// §5：只给安全动作，不自动 Retry
		assertTrue(find(projection.allowedActions(), RecoveryActionType.WAIT).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.VIEW_DETAILS).enabled());
		AllowedAction retryPush = find(projection.allowedActions(), RecoveryActionType.RETRY_PUSH);
		assertTrue(retryPush == null || !retryPush.enabled(),
			"SUSPECTED_STALL 不自动给 Retry");
	}

	// ==================== V1-E 新测试 4：新 progress 清除 SUSPECTED_STALL（无粘性） ====================

	@Test
	void newProgressClearsSuspectedStall() {
		TaskRecord task = task(TaskStatus.CODING);
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pushInFlightPipeline());
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		stubPushInFlight(pushPushingSince(40));
		assertEquals(ProgressState.SUSPECTED_STALL, service.getProjection(TASK_ID).progressState());

		// 实体更新（updatedAt=now）-> 投影自动恢复 RUNNING（无粘性 stall flag）
		stubPushInFlight(pushPushingSince(0));
		assertEquals(ProgressState.RUNNING, service.getProjection(TASK_ID).progressState(),
			"后续 progress 出现后 SUSPECTED_STALL 自动清除");
	}

	// ==================== V1-E 新测试 5：人工 gate 永不判 stall ====================

	@Test
	void humanApprovalNeverProjectsStall() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.WAITING_REMOTE_PUSH_APPROVAL);
		pipeline.bindApproval("app-1");
		pipeline.markWaitingApproval();
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		// 审批挂了一个小时也绝不 stall
		when(approvalRepository.get("app-1")).thenReturn(RemotePushApproval.restore(
			"app-1", TASK_ID, "ws-1", "branch", "commit-1", "hash", "origin",
			"refs/heads/branch", Instant.now().minusSeconds(3600),
			Instant.now().minusSeconds(3600), RemotePushApprovalStatus.PENDING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_HUMAN, projection.progressState(),
			"人工 gate 永不判 stall");
		assertNull(projection.blocker());
	}

	// ==================== V1-E 新测试 6：PUSH_TIMEOUT -> FAILED（不是 stall） ====================

	@Test
	void pushTimeoutProjectsFailedRecoverableNotStall() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.bindApproval("app-1");
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Remote push failed: git push origin task-1 Command timed out after 60 seconds");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(approvalRepository.get("app-1"))
			.thenReturn(approval(RemotePushApprovalStatus.CONSUMED));
		when(diagnosisService.diagnose(TASK_ID))
			.thenReturn(diagnosis("PUSH_TIMEOUT", "Push", true));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.FAILED_RECOVERABLE, projection.progressState(),
			"明确 timeout -> FAILED_RECOVERABLE，不是 SUSPECTED_STALL");
		assertTrue(find(projection.allowedActions(), RecoveryActionType.RETRY_PUSH).enabled());
	}

	// ==================== V1-E 新测试 7：CI 正常 RUNNING -> WAITING_EXTERNAL ====================

	@Test
	void ciRunningWithFreshPollIsWaitingExternal() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(ci(CiStatus.RUNNING));
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_EXTERNAL, projection.progressState());
		assertFalse(projection.progressState() == ProgressState.SUSPECTED_STALL,
			"CI 正常 RUNNING 不判 stall");
	}

	// ==================== V1-E 新测试 8：无 poll 证据的 CI 不判 stall ====================

	@Test
	void staleCiProjectsSuspectedStallOnlyWithEvidence() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		// CI 已 RUNNING 30 分钟，但无持久化 poll 时间戳 -> 无明确 stale evidence -> 不判 stall
		CiRunRecord longRunning = new CiRunRecord("ci-1", TASK_ID, "pr-1", "github",
			"branch", "hash", Instant.now().minusSeconds(1800));
		longRunning.markRunning();
		when(ciRepository.get("ci-1")).thenReturn(longRunning);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_EXTERNAL, projection.progressState(),
			"无 poll/update 证据时 CI 不判 stall（不凭 elapsed time）");
		assertFalse(projection.progressState() == ProgressState.SUSPECTED_STALL);
	}

	// ==================== V1-E 新测试 9：长 Validation 有进度 -> RUNNING ====================

	@Test
	void longValidationWithProgressRemainsRunning() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.VALIDATING);
		pipeline.bindValidation("v-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		ValidationRun longRun = validation(ValidationStatus.RUNNING);
		longRun.setStartedAt(Instant.now().minusSeconds(600)); // Maven 跑了 10 分钟
		when(validationService.get("v-1")).thenReturn(longRun);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"禁止因为 Maven 跑得久就判 STALL（Validation 不判 stall）");
		assertNull(projection.blocker());
	}

	// ==================== V1-E 新测试 10：矛盾进度数据 -> STATE_CORRUPTION ====================

	@Test
	void contradictoryProgressDataProjectsStateCorruption() {
		TaskRecord task = task(TaskStatus.CODING);
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.VALIDATING);
		pipeline.bindValidation("v-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		// entity RUNNING 但 completedAt 已存在 -> 数据矛盾，不是 stall
		ValidationRun contradictory = validation(ValidationStatus.RUNNING);
		contradictory.setCompletedAt(Instant.now());
		when(validationService.get("v-1")).thenReturn(contradictory);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.BLOCKED, projection.progressState(),
			"RUNNING + completedAt 并存 -> STATE_CORRUPTION（不是 stall）");
		assertEquals("STATE_INCONSISTENCY", projection.blocker().code());
		assertEquals(3, projection.allowedActions().size());
	}

	// ==================== RUNTIME-RELIABILITY-V1：CI poll 证据 ====================

	private DeliveryPipeline ciPipelineWithRun(CiRunRecord run) {
		DeliveryPipeline pipeline = pipeline();
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.bindPullRequest("pr-1");
		pipeline.bindCiRun("ci-1");
		stubTask(task(TaskStatus.CODING));
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);
		when(pullRequestService.get("pr-1")).thenReturn(Optional.of(pr(PullRequestStatus.OPEN)));
		when(ciRepository.get("ci-1")).thenReturn(run);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);
		return pipeline;
	}

	@Test
	void ciRunningWithStalePollEvidenceProjectsSuspectedStall() {
		CiRunRecord run = ci(CiStatus.RUNNING);
		run.markPolled(Instant.now().minusSeconds(180)); // 3m 前最后 poll（阈值 2m）
		ciPipelineWithRun(run);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.SUSPECTED_STALL, projection.progressState(),
			"poller 长期无证据且 provider 仍 RUNNING -> SUSPECTED_STALL（不伪造失败）");
		assertEquals("CI_POLL_STALLED", projection.blocker().code());
		assertTrue(find(projection.allowedActions(), RecoveryActionType.REFRESH).enabled());
		assertNull(find(projection.allowedActions(), RecoveryActionType.RETRY));
	}

	@Test
	void ciRunningWithFreshPollStaysWaitingExternal() {
		CiRunRecord run = ci(CiStatus.RUNNING);
		run.markPolled(Instant.now().minusSeconds(10)); // 10s 前 poll 过
		ciPipelineWithRun(run);

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.WAITING_EXTERNAL, projection.progressState(),
			"provider RUNNING + 有新鲜 poll 证据 -> WAITING_EXTERNAL");
	}

	// ==================== RUNTIME-RELIABILITY-V1：EXECUTION 心跳证据 ====================

	private ExecutionAttempt runningAttempt(Instant heartbeatAt) {
		return ExecutionAttempt.restore("attempt-1", "job-1", 1, "exec-1",
			ExecutionAttemptStatus.RUNNING, null, null, null, heartbeatAt, null, 0,
			Instant.now().minusSeconds(600), Instant.now().minusSeconds(600), null);
	}

	private ExecutionRecordDetail executionRunningDetail() {
		// RUNNING 记录 completedAt 必须为 null（否则触发 STATE_CORRUPTION）
		return new ExecutionRecordDetail("exec-1", TASK_ID, "agent", "executor", "RUNNING",
			"message", "output", null, List.of(), "exec-1", "job-1", "pr-1", "step-1",
			"attempt-1", "/ws/execution", "sandbox", null, "branch", "before", "after",
			1, null, null, null, null, null, null, null, "CODING", null,
			Instant.now().minusSeconds(300), null);
	}

	private DeliveryPipeline preDeliveryPipelineWithExecution(ExecutionRecordDetail detail) {
		stubTask(task(TaskStatus.CODING, "pr-1"));
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		PlanRun plan = planRun(PlanRunStatus.SUCCESS);
		when(planRunRepository.get("pr-1")).thenReturn(plan);
		stubExecution(detail);
		ExecutionWorkspace ready = workspace(ExecutionWorkspaceStatus.READY);
		when(promotionService.findWorkspace(TASK_ID)).thenReturn(ready);
		when(changeService.getChangesByTask(TASK_ID)).thenReturn(List.of());
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);
		return null;
	}

	@Test
	void executionRunningWithStaleHeartbeatProjectsSuspectedStall() {
		preDeliveryPipelineWithExecution(executionRunningDetail());
		when(executionAttemptRepository.getByJob("job-1"))
			.thenReturn(List.of(runningAttempt(Instant.now().minusSeconds(1800)))); // 30m 前心跳

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(Stage.EXECUTION, projection.currentStage());
		assertEquals(ProgressState.SUSPECTED_STALL, projection.progressState(),
			"RUNNING 但心跳超 15m 阈值 -> SUSPECTED_STALL");
		assertEquals("EXECUTION_STALLED", projection.blocker().code());
	}

	@Test
	void executionRunningWithFreshHeartbeatStaysRunning() {
		preDeliveryPipelineWithExecution(executionRunningDetail());
		when(executionAttemptRepository.getByJob("job-1"))
			.thenReturn(List.of(runningAttempt(Instant.now().minusSeconds(60)))); // 1m 前心跳

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"新鲜心跳 -> RUNNING（不误判）");
		assertNull(projection.blocker());
	}

	@Test
	void executionRunningWithoutHeartbeatEvidenceStaysRunning() {
		preDeliveryPipelineWithExecution(executionRunningDetail());
		when(executionAttemptRepository.getByJob("job-1")).thenReturn(List.of());

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.RUNNING, projection.progressState(),
			"无心跳证据 -> 不伪造 stall，保持 RUNNING");
	}

	// ==================== WORKFLOW-TIMELINE-FACT-CONSISTENCY-FIX ====================
	// CASE 1：Task COMPLETED + ChangeSet CREATED + 无 Validation/Commit/Push/PR/CI/Delivery
	// -> completedStages 只能含真实发生的前置阶段，绝不能含未发生的 delivery 阶段。

	@Test
	void completedWithoutDeliveryOnlyMarksRealPreDeliveryStages() {
		TaskRecord task = task(TaskStatus.COMPLETED, "pr-1");
		stubTask(task);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(null);
		when(diagnosisService.diagnose(TASK_ID)).thenReturn(null);
		stubPreDelivery(planRun(PlanRunStatus.SUCCESS),
			executionDetail("SUCCESS", null, null),
			workspace(ExecutionWorkspaceStatus.COMPLETED), null);
		when(changeService.getChangesByTask(TASK_ID))
			.thenReturn(List.of(change(ChangeStatus.CREATED)));

		RecoveryProjection projection = service.getProjection(TASK_ID);

		assertEquals(ProgressState.COMPLETED, projection.progressState());
		assertEquals(Stage.COMPLETE, projection.currentStage());
		List<Stage> completed = projection.recoveryPoint().completedStages();
		// 真实发生的前置阶段可标记完成
		assertTrue(completed.contains(Stage.PLANNING), "planRun 存在 -> PLANNING 完成");
		assertTrue(completed.contains(Stage.EXECUTION), "execution SUCCESS -> EXECUTION 完成");
		assertTrue(completed.contains(Stage.CHANGE), "change CREATED -> CHANGE 完成");
		// 无 ValidationRun / QualityGate / Commit / Push / PR / CI 事实 -> 绝不能 completed
		assertFalse(completed.contains(Stage.VALIDATION), "无 ValidationRun 不能 completed");
		assertFalse(completed.contains(Stage.QUALITY_GATE), "无 QualityGate 不能 completed");
		assertFalse(completed.contains(Stage.COMMIT), "无 CommitRecord 不能 completed");
		assertFalse(completed.contains(Stage.REMOTE_PUSH), "无成功 Push 不能 completed");
		assertFalse(completed.contains(Stage.PULL_REQUEST), "无 PR 不能 completed");
		assertFalse(completed.contains(Stage.CI), "无 CI Run 不能 completed");
		assertFalse(completed.contains(Stage.COMPLETE),
			"无 DeliveryPipeline COMPLETE 不能把 Complete 标为 completed");
	}
}

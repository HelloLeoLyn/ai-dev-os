package com.aidevos.orchestrator.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.ci.CiService;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceStatus;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.qualitygate.QualityGateDecision;
import com.aidevos.orchestrator.qualitygate.QualityGateResult;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.remote.InMemoryRemotePushApprovalRepository;
import com.aidevos.orchestrator.remote.RemoteGitService;
import com.aidevos.orchestrator.remote.RemotePushApprovalService;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.validation.InMemoryValidationRepository;
import com.aidevos.orchestrator.validation.ValidationRun;
import com.aidevos.orchestrator.validation.ValidationService;
import com.aidevos.orchestrator.validation.ValidationStatus;
import com.aidevos.orchestrator.validationplan.InMemoryValidationRunResultRepository;
import com.aidevos.orchestrator.validationplan.ValidationPlanExecutionService;
import com.aidevos.orchestrator.validationplan.ValidationPlanService;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.CheckSource;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.CheckType;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.ConfidenceLevel;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.RiskLevel;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.ValidationCheck;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.ValidationMode;
import com.aidevos.orchestrator.validationplan.ValidationPlanModels.ValidationPlan;
import com.aidevos.orchestrator.workspace.Workspace;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import com.aidevos.orchestrator.workspace.WorkspaceStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SELF-HOSTING-GATE-BLOCKER-04：显式人工恢复入口 resumeFromFailure(taskId)。
 * 仅 FAILED pipeline 可 resume；复用 reconcile/reuse，不重复已产生实体。
 */
class DeliveryResumeEndpointTest {

	private static final String TASK_ID = "task-1";
	private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

	@TempDir
	java.nio.file.Path executionWorkspaceDir;

	private InMemoryDeliveryPipelineRepository pipelineRepository;
	private ChangeService changeService;
	private InMemoryChangeRepository changeRepository;
	private ValidationService validationService;
	private QualityGateService qualityGateService;
	private CommitService commitService;
	private DeliveryPipelineService pipelineService;
	private AuditService auditService;
	private WorkspaceService workspaceService;

	@BeforeEach
	void setUp() throws Exception {
		pipelineRepository = new InMemoryDeliveryPipelineRepository();
		auditService = new AuditService(new InMemoryAuditRepository());
		workspaceService = mock(WorkspaceService.class);
		Workspace workspace = new Workspace("workspace-1", "project-a", "/tmp/repo",
			"ai-dev-os/task/task-1", WorkspaceStatus.READY, NOW, NOW);
		when(workspaceService.getWorkspace("workspace-1")).thenReturn(Optional.of(workspace));
		when(workspaceService.checkGitStatus("workspace-1"))
			.thenReturn(new com.aidevos.orchestrator.workspace.git.GitStatus(
				"ai-dev-os/task/task-1", 1, 0, 0));
		when(workspaceService.getGitDiff("workspace-1"))
			.thenReturn(new com.aidevos.orchestrator.workspace.git.GitDiff(1, 1, 0, "1 file changed"));
		when(workspaceService.getGitDiffContent("workspace-1"))
			.thenReturn("diff --git a/a.txt b/a.txt\n");
		changeRepository = new InMemoryChangeRepository();
		changeService = new ChangeService(changeRepository, workspaceService, auditService);

		validationService = mock(ValidationService.class);
		qualityGateService = mock(QualityGateService.class);
		QualityGateResult gate = new QualityGateResult();
		gate.setGateResultId("gate-1");
		gate.setDecision(QualityGateDecision.REQUIRE_APPROVAL);
		gate.setApprovalId("approval-1");
		gate.setStatus(com.aidevos.orchestrator.qualitygate.QualityGateStatus.EVALUATED);
		when(qualityGateService.evaluate(anyString())).thenReturn(gate);
		when(qualityGateService.get(anyString())).thenReturn(gate);

		commitService = mock(CommitService.class);
		RemotePushApprovalService approvalService = new RemotePushApprovalService(
			new InMemoryRemotePushApprovalRepository(), auditService);
		RemoteGitService remoteGitService = new RemoteGitService(
			new com.aidevos.orchestrator.remote.InMemoryRemoteRepository(), commitService,
			workspaceService, mock(com.aidevos.orchestrator.workspace.git.GitCommandExecutor.class),
			auditService, approvalService);
		pipelineService = new DeliveryPipelineService(pipelineRepository, changeService,
			validationService, qualityGateService, commitService, remoteGitService,
			approvalService, mock(PullRequestService.class), mock(CiService.class),
			auditService, mock(com.aidevos.orchestrator.taskcenter.TaskCenterService.class),
			mock(com.aidevos.orchestrator.project.ProjectService.class));
		approvalService.setDeliveryPipelineService(pipelineService);
		changeService.setDeliveryPipelineService(pipelineService);
	}

	private ChangeSet approvedChange() {
		ChangeSet change = changeService.createChange(TASK_ID, "workspace-1", "project-a",
			"exec-1", "ai-dev-os/task/task-1");
		changeService.startReview(change.getChangeId());
		change.markApproved("user-1");
		changeRepository.save(change);
		return changeService.getChange(change.getChangeId()).orElseThrow();
	}

	private DeliveryPipeline failedPipeline(ChangeSet change) {
		DeliveryPipeline pipeline = new DeliveryPipeline(TASK_ID, NOW);
		pipeline.bindChangeSet(change.getChangeId());
		pipeline.bindExecutionWorkspace("workspace-1");
		pipeline.advanceTo(DeliveryStage.VALIDATING);
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Validation failed: Approved change is not bound to a completed execution workspace");
		pipelineRepository.save(pipeline);
		return pipeline;
	}

	private void mockValidationSuccess() {
		ValidationRun run = new ValidationRun("validation-1", TASK_ID, "project-a",
			"workspace-1", null, "exec-1");
		run.setChangeSetId("change-1");
		run.setDelivery(true);
		run.setStatus(ValidationStatus.SUCCESS);
		when(validationService.startDelivery(anyString())).thenReturn(run);
		when(validationService.get(anyString())).thenReturn(run);
		when(validationService.findReusableDeliveryRun(anyString(), anyString()))
			.thenReturn(null);
	}

	/** 1. FAILED → resume → validation 通过 → 继续推进 */
	@Test
	void failedPipelineCanResumeAndAdvance() {
		ChangeSet change = approvedChange();
		DeliveryPipeline failed = failedPipeline(change);
		assertEquals(DeliveryStatus.FAILED, failed.getStatus());
		mockValidationSuccess();

		DeliveryPipeline resumed = pipelineService.resumeFromFailure(TASK_ID);

		assertEquals(DeliveryStatus.WAITING_APPROVAL, resumed.getStatus(),
			"resume 后应推进到人工 Gate（Quality Gate REQUIRE_APPROVAL），而非停留在 FAILED");
		assertEquals(DeliveryStage.QUALITY_GATE, resumed.getCurrentStage());
		assertNotNull(resumed.getValidationRunId());
		verify(validationService).startDelivery(anyString());
	}

	/** 2. resume 不重复已产生实体（已绑定 commit 不再 commit） */
	@Test
	void resumeDoesNotDuplicateExistingEntities() {
		ChangeSet change = approvedChange();
		DeliveryPipeline pipeline = failedPipeline(change);
		pipeline.bindCommit("commit-existing");
		pipelineRepository.save(pipeline);
		mockValidationSuccess();

		DeliveryPipeline resumed = pipelineService.resumeFromFailure(TASK_ID);

		assertEquals("commit-existing", resumed.getCommitId(),
			"已存在 commit 必须复用，不重新创建");
		verify(commitService, never()).commit(anyString());
	}

	/** 3. 非 FAILED pipeline 不允许误 resume */
	@Test
	void nonFailedPipelineCannotResume() {
		approvedChange();
		// RUNNING
		DeliveryPipeline running = new DeliveryPipeline(TASK_ID, NOW);
		running.advanceTo(DeliveryStage.CHANGE_READY);
		pipelineRepository.save(running);
		assertThrows(IllegalStateException.class,
			() -> pipelineService.resumeFromFailure(TASK_ID));

		// WAITING_APPROVAL
		DeliveryPipeline waiting = new DeliveryPipeline(TASK_ID, NOW);
		waiting.advanceTo(DeliveryStage.WAITING_REMOTE_PUSH_APPROVAL);
		waiting.markWaitingApproval();
		pipelineRepository.save(waiting);
		assertThrows(IllegalStateException.class,
			() -> pipelineService.resumeFromFailure(TASK_ID));

		// COMPLETE
		DeliveryPipeline complete = new DeliveryPipeline(TASK_ID, NOW);
		complete.markComplete();
		pipelineRepository.save(complete);
		assertThrows(IllegalStateException.class,
			() -> pipelineService.resumeFromFailure(TASK_ID));

		// 无 pipeline
		assertThrows(IllegalStateException.class,
			() -> pipelineService.resumeFromFailure("task-none"));
	}

	/** 4. Self-Hosting 形态：PROMOTED workspace + APPROVED change + FAILED validation pipeline → resume → Validation SUCCESS → Quality Gate */
	@Test
	void promotedWorkspaceFailedValidationPipelineResumesIntoQualityGate() throws Exception {
		ChangeSet change = approvedChange();
		DeliveryPipeline failed = failedPipeline(change);
		assertEquals(DeliveryStatus.FAILED, failed.getStatus());

		// 真实 ValidationService + PROMOTED workspace（BLOCKER-03 修复后 guard 通过）
		TaskCenterService taskCenterService = mock(TaskCenterService.class);
		when(taskCenterService.getTask(TASK_ID)).thenReturn(Optional.of(
			new TaskRecord(TASK_ID, "t", "d", "project-a", "workspace-1",
				com.aidevos.orchestrator.taskcenter.ExecutionMode.READ_WRITE)));
		ExecutionWorkspacePromotionService promotion =
			mock(ExecutionWorkspacePromotionService.class);
		ExecutionWorkspace executionWorkspace = mock(ExecutionWorkspace.class);
		when(executionWorkspace.getId()).thenReturn("workspace-1");
		when(executionWorkspace.getStatus()).thenReturn(ExecutionWorkspaceStatus.PROMOTED);
		when(executionWorkspace.getExecutionWorkspace()).thenReturn(executionWorkspaceDir.toString());
		when(executionWorkspace.getExecutionBranch()).thenReturn("ai-dev-os/task/task-1");
		when(executionWorkspace.getBaseRevision()).thenReturn("base-1");
		when(promotion.findWorkspace(TASK_ID)).thenReturn(executionWorkspace);
		when(promotion.changeFingerprint(TASK_ID)).thenReturn("fp-1");
		java.nio.file.Files.createDirectories(
			executionWorkspaceDir.resolve("services/orchestrator"));

		CommandExecutor commandExecutor = mock(CommandExecutor.class);
		CommandResult success = new CommandResult();
		success.setSuccess(true);
		success.setExitCode(0);
		success.setOutput("ok");
		when(commandExecutor.execute(ArgumentMatchers.any(CommandOptions.class)))
			.thenReturn(success);
		ValidationPlanService planService = mock(ValidationPlanService.class);
		ValidationCheck compile = new ValidationCheck(CheckType.BACKEND_COMPILE, "maven",
			"services/orchestrator", List.of("compile"), true, "mandatory",
			CheckSource.MANDATORY, 300);
		ValidationPlan plan = new ValidationPlan(TASK_ID, change.getChangeId(),
			ValidationMode.AUTO, "TARGETED", RiskLevel.MEDIUM, ConfidenceLevel.HIGH,
			List.of(compile), null, null, List.of(), false, NOW);
		when(planService.generate(anyString(), anyString(),
			ArgumentMatchers.anyList(),
			ArgumentMatchers.eq(ValidationMode.AUTO), ArgumentMatchers.isNull()))
			.thenReturn(plan);
		ValidationService realValidation = new ValidationService(
			new InMemoryValidationRepository(), taskCenterService, workspaceService,
			mock(com.aidevos.orchestrator.validation.provider.ProjectCapabilityDetector.class),
			List.of(), mock(com.aidevos.orchestrator.validation.ValidationEvidenceService.class),
			auditService);
		realValidation.setChangeService(changeService);
		realValidation.setExecutionWorkspaces(promotion);
		realValidation.setValidationPlanServices(planService,
			new ValidationPlanExecutionService(commandExecutor, promotion,
				new InMemoryValidationRunResultRepository()));

		// 用真实 ValidationService 重建 pipelineService
		RemotePushApprovalService approvalService = new RemotePushApprovalService(
			new InMemoryRemotePushApprovalRepository(), auditService);
		RemoteGitService remoteGitService = new RemoteGitService(
			new com.aidevos.orchestrator.remote.InMemoryRemoteRepository(), commitService,
			workspaceService, mock(com.aidevos.orchestrator.workspace.git.GitCommandExecutor.class),
			auditService, approvalService);
		DeliveryPipelineService realPipeline = new DeliveryPipelineService(
			pipelineRepository, changeService, realValidation, qualityGateService,
			commitService, remoteGitService, approvalService, mock(PullRequestService.class),
			mock(CiService.class), auditService,
			mock(com.aidevos.orchestrator.taskcenter.TaskCenterService.class),
			mock(com.aidevos.orchestrator.project.ProjectService.class));
		approvalService.setDeliveryPipelineService(realPipeline);

		DeliveryPipeline resumed = realPipeline.resumeFromFailure(TASK_ID);

		assertEquals(DeliveryStatus.WAITING_APPROVAL, resumed.getStatus(),
			"PROMOTED workspace + APPROVED change → resume → Validation SUCCESS → Quality Gate 等待人工审批");
		assertEquals(DeliveryStage.QUALITY_GATE, resumed.getCurrentStage());
		ValidationRun run = realValidation.get(resumed.getValidationRunId());
		assertEquals(ValidationStatus.SUCCESS, run.getStatus(),
			"Validation 在 PROMOTED workspace 上必须成功（BLOCKER-03 修复验证）");
	}
}

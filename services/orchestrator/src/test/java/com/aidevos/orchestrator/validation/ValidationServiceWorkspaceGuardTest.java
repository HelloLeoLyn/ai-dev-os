package com.aidevos.orchestrator.validation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceStatus;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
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
import com.aidevos.orchestrator.workspace.git.GitDiff;
import com.aidevos.orchestrator.workspace.git.GitStatus;
import com.aidevos.orchestrator.workspace.Workspace;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import com.aidevos.orchestrator.workspace.WorkspaceStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SELF-HOSTING-GATE-BLOCKER-03-FIX：
 * startDelivery 的 workspace guard 接受 COMPLETED 与 PROMOTED；
 * null / id 不匹配 / FAILED 等仍 fail-closed。
 */
class ValidationServiceWorkspaceGuardTest {

	private static final String TASK_ID = "task-1";
	private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

	@TempDir
	java.nio.file.Path executionWorkspaceDir;

	private ChangeService changeService;
	private InMemoryChangeRepository changeRepository;
	private ExecutionWorkspacePromotionService promotion;
	private ValidationService validationService;
	private CommandExecutor commandExecutor;

	@BeforeEach
	void setUp() throws Exception {
		AuditService auditService = new AuditService(new InMemoryAuditRepository());
		WorkspaceService workspaceService = mock(WorkspaceService.class);
		Workspace workspace = new Workspace("workspace-1", "project-a", "/tmp/repo",
			"ai-dev-os/task/task-1", WorkspaceStatus.READY, NOW, NOW);
		when(workspaceService.getWorkspace("workspace-1")).thenReturn(Optional.of(workspace));
		when(workspaceService.checkGitStatus("workspace-1"))
			.thenReturn(new GitStatus(
				"ai-dev-os/task/task-1", 1, 0, 0));
		when(workspaceService.getGitDiff("workspace-1"))
			.thenReturn(new GitDiff(1, 1, 0, "1 file changed"));
		when(workspaceService.getGitDiffContent("workspace-1"))
			.thenReturn("diff --git a/a.txt b/a.txt\n");
		changeRepository = new InMemoryChangeRepository();
		changeService = new ChangeService(changeRepository, workspaceService, auditService);

		commandExecutor = mock(CommandExecutor.class);
		CommandResult success = new CommandResult();
		success.setSuccess(true);
		success.setExitCode(0);
		success.setOutput("ok");
		when(commandExecutor.execute(ArgumentMatchers.any(CommandOptions.class)))
			.thenReturn(success);

		promotion = mock(ExecutionWorkspacePromotionService.class);
		when(promotion.changeFingerprint(TASK_ID)).thenReturn("change-fp-1");

		TaskCenterService taskCenterService = mock(TaskCenterService.class);
		when(taskCenterService.getTask(TASK_ID)).thenReturn(Optional.of(
			new TaskRecord(TASK_ID, "t", "d", "project-a", "workspace-1",
				com.aidevos.orchestrator.taskcenter.ExecutionMode.READ_WRITE)));

		validationService = new ValidationService(new InMemoryValidationRepository(),
			taskCenterService, workspaceService,
			mock(com.aidevos.orchestrator.validation.provider.ProjectCapabilityDetector.class),
			List.of(), mock(com.aidevos.orchestrator.validation.ValidationEvidenceService.class),
			auditService);
		validationService.setChangeService(changeService);
		validationService.setExecutionWorkspaces(promotion);

		ValidationPlanService planService = mock(ValidationPlanService.class);
		ValidationCheck compile = new ValidationCheck(CheckType.BACKEND_COMPILE, "maven",
			"services/orchestrator", List.of("compile"), true, "mandatory",
			CheckSource.MANDATORY, 300);
		ValidationPlan plan = new ValidationPlan(TASK_ID, "change-1", ValidationMode.AUTO,
			"TARGETED", RiskLevel.MEDIUM, ConfidenceLevel.HIGH, List.of(compile), null,
			null, List.of(), false, NOW);
		when(planService.generate(anyString(), anyString(), anyList(),
			eq(ValidationMode.AUTO), isNull())).thenReturn(plan);
		ValidationPlanExecutionService executionService =
			new ValidationPlanExecutionService(commandExecutor, promotion,
				new InMemoryValidationRunResultRepository());
		validationService.setValidationPlanServices(planService, executionService);
	}

	private ExecutionWorkspace workspace(ExecutionWorkspaceStatus status, String id) {
		ExecutionWorkspace execution = mock(ExecutionWorkspace.class);
		when(execution.getId()).thenReturn(id);
		when(execution.getStatus()).thenReturn(status);
		when(execution.getExecutionWorkspace()).thenReturn(executionWorkspaceDir.toString());
		when(execution.getExecutionBranch()).thenReturn("ai-dev-os/task/task-1");
		when(execution.getBaseRevision()).thenReturn("base-1");
		return execution;
	}

	private ChangeSet approvedChange() {
		ChangeSet change = changeService.createChange(TASK_ID, "workspace-1", "project-a",
			"exec-1", "ai-dev-os/task/task-1");
		changeService.startReview(change.getChangeId());
		change.markApproved("user-1");
		changeRepository.save(change);
		return changeService.getChange(change.getChangeId()).orElseThrow();
	}

	/** 1. PROMOTED + APPROVED change + workspaceId 匹配 → Validation 继续生成 run */
	@Test
	void startDeliveryWithPromotedWorkspaceProceeds() throws Exception {
		ChangeSet change = approvedChange();
		ExecutionWorkspace execution =
			workspace(ExecutionWorkspaceStatus.PROMOTED, "workspace-1");
		when(promotion.findWorkspace(TASK_ID)).thenReturn(execution);
		java.nio.file.Files.createDirectories(
			executionWorkspaceDir.resolve("services/orchestrator"));

		ValidationRun run = validationService.startDelivery(change.getChangeId());

		assertEquals(ValidationStatus.SUCCESS, run.getStatus());
		assertEquals("workspace-1", run.getExecutionWorkspaceId());
	}

	/** 2. COMPLETED → 保持原有行为 */
	@Test
	void completedWorkspaceStillProceeds() throws Exception {
		ChangeSet change = approvedChange();
		ExecutionWorkspace execution =
			workspace(ExecutionWorkspaceStatus.COMPLETED, "workspace-1");
		when(promotion.findWorkspace(TASK_ID)).thenReturn(execution);
		java.nio.file.Files.createDirectories(
			executionWorkspaceDir.resolve("services/orchestrator"));

		ValidationRun run = validationService.startDelivery(change.getChangeId());

		assertEquals(ValidationStatus.SUCCESS, run.getStatus());
	}

	/** 3. workspace null / id 不匹配 / FAILED → 继续 fail-closed 拒绝 */
	@Test
	void invalidWorkspaceStillFailsClosed() throws Exception {
		ChangeSet change = approvedChange();
		java.nio.file.Files.createDirectories(
			executionWorkspaceDir.resolve("services/orchestrator"));

		// null workspace
		when(promotion.findWorkspace(TASK_ID)).thenReturn(null);
		assertThrows(IllegalStateException.class,
			() -> validationService.startDelivery(change.getChangeId()));

		// id 不匹配（change 绑定 workspace-1，workspace 是别的）
		ExecutionWorkspace other =
			workspace(ExecutionWorkspaceStatus.PROMOTED, "workspace-other");
		when(promotion.findWorkspace(TASK_ID)).thenReturn(other);
		IllegalStateException mismatch = assertThrows(IllegalStateException.class,
			() -> validationService.startDelivery(change.getChangeId()));
		assertTrue(mismatch.getMessage().contains(
			"not bound to a completed execution workspace"));

		// FAILED 状态
		ExecutionWorkspace failedWs =
			workspace(ExecutionWorkspaceStatus.FAILED, "workspace-1");
		when(promotion.findWorkspace(TASK_ID)).thenReturn(failedWs);
		IllegalStateException failedEx = assertThrows(IllegalStateException.class,
			() -> validationService.startDelivery(change.getChangeId()));
		assertTrue(failedEx.getMessage().contains(
			"not bound to a completed execution workspace"));
	}
}

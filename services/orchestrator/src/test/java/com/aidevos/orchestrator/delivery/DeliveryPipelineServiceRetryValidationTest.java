package com.aidevos.orchestrator.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.ChangeStatus;
import com.aidevos.orchestrator.ci.CiService;
import com.aidevos.orchestrator.commit.CommitRecord;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.commit.CommitStatus;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceStatus;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.qualitygate.QualityGateDecision;
import com.aidevos.orchestrator.qualitygate.QualityGateResult;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.qualitygate.QualityGateStatus;
import com.aidevos.orchestrator.remote.RemoteGitService;
import com.aidevos.orchestrator.remote.RemotePushApproval;
import com.aidevos.orchestrator.remote.RemotePushApprovalService;
import com.aidevos.orchestrator.remote.RemotePushApprovalStatus;
import com.aidevos.orchestrator.validation.ValidationRun;
import com.aidevos.orchestrator.validation.ValidationService;
import com.aidevos.orchestrator.validation.ValidationStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V1-D：DeliveryPipelineService.retryValidation 正式 authority 测试。
 *
 * 重点证明（§十四）：
 * - FAILED Validation run A -> RETRY_VALIDATION -> 新 run B -> pipeline bind B
 * - run A 保留历史；Quality Gate 读取 B；pipeline 可继续
 * - 重复 retry 不创建 C（状态机前置拒绝）
 * - Coding/Review/Workspace 不重跑
 */
class DeliveryPipelineServiceRetryValidationTest {

	private static final String TASK_ID = "task-1";

	private final InMemoryDeliveryPipelineRepository repository =
		new InMemoryDeliveryPipelineRepository();
	private final ChangeService changeService = mock(ChangeService.class);
	private final ValidationService validationService = mock(ValidationService.class);
	private final QualityGateService qualityGateService = mock(QualityGateService.class);
	private final CommitService commitService = mock(CommitService.class);
	private final RemoteGitService remoteGitService = mock(RemoteGitService.class);
	private final RemotePushApprovalService approvalService =
		mock(RemotePushApprovalService.class);
	private final PullRequestService pullRequestService = mock(PullRequestService.class);
	private final CiService ciService = mock(CiService.class);
	private final AuditService auditService = mock(AuditService.class);
	private final ExecutionWorkspaceService executionWorkspaceService =
		mock(ExecutionWorkspaceService.class);

	private DeliveryPipelineService service;

	@BeforeEach
	void setUp() {
		service = new DeliveryPipelineService(repository, changeService, validationService,
			qualityGateService, commitService, remoteGitService, approvalService,
			pullRequestService, ciService, auditService,
			mock(com.aidevos.orchestrator.taskcenter.TaskCenterService.class),
			mock(com.aidevos.orchestrator.project.ProjectService.class));
		service.setExecutionWorkspaceService(executionWorkspaceService);
	}

	// ==================== fixtures ====================

	private DeliveryPipeline failedPipelineAtValidation() {
		DeliveryPipeline pipeline = new DeliveryPipeline(TASK_ID, Instant.now().minusSeconds(300));
		pipeline.bindChangeSet("change-1");
		pipeline.bindExecutionWorkspace("ws-exec-1");
		pipeline.bindValidation("run-A");
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Validation failed: backend tests failed");
		return pipeline;
	}

	private ValidationRun run(String id, ValidationStatus status) {
		ValidationRun run = new ValidationRun(id, TASK_ID, "p-1", "ws-1", null, "exec-1");
		run.setStatus(status);
		run.setChangeSetId("change-1");
		return run;
	}

	private ChangeSet approvedChange() {
		ChangeSet change = new ChangeSet("change-1", TASK_ID, "ws-exec-1", "p-1", "exec-1",
			"branch", "diff", "stat", 1, 2, 0, 1, 1, 0, Instant.now().minusSeconds(600));
		change.markReviewing();
		change.markApproved("tester");
		return change;
	}

	private ExecutionWorkspace completedWorkspace() {
		ExecutionWorkspace workspace = mock(ExecutionWorkspace.class);
		when(workspace.getId()).thenReturn("ws-exec-1");
		when(workspace.getStatus()).thenReturn(ExecutionWorkspaceStatus.COMPLETED);
		return workspace;
	}

	private RemotePushApproval pendingApproval() {
		return RemotePushApproval.restore("app-2", TASK_ID, "ws-exec-1", "branch",
			"commit-1", "hash", "origin", "refs/heads/branch",
			Instant.now(), Instant.now(), RemotePushApprovalStatus.PENDING);
	}

	private void stubHappyPath(ValidationRun newRun) {
		ExecutionWorkspace workspace = completedWorkspace();
		ChangeSet change = approvedChange();
		RemotePushApproval approval = pendingApproval();
		when(changeService.getChange("change-1")).thenReturn(Optional.of(change));
		when(executionWorkspaceService.findByTaskId(TASK_ID)).thenReturn(workspace);
		when(validationService.get("run-A")).thenReturn(run("run-A", ValidationStatus.FAILED));
		when(validationService.get(newRun.getValidationRunId())).thenReturn(newRun);
		when(validationService.findReusableDeliveryRun(TASK_ID, "change-1")).thenReturn(null);
		when(validationService.startDelivery("change-1")).thenReturn(newRun);
		QualityGateResult gate = new QualityGateResult();
		gate.setGateResultId("g-1");
		gate.setDecision(QualityGateDecision.PASS);
		gate.setStatus(QualityGateStatus.APPROVED);
		when(qualityGateService.evaluate(anyString())).thenReturn(gate);
		when(qualityGateService.get("g-1")).thenReturn(gate);
		when(commitService.getCommitsByTask(TASK_ID)).thenReturn(List.of());
		when(commitService.commit("change-1")).thenReturn(CommitRecord.restore(
			"commit-1", "change-1", TASK_ID, "ws-exec-1", "branch", "msg",
			CommitStatus.SUCCESS, "abc123", Instant.now(), Instant.now()));
		when(approvalService.getByTask(TASK_ID)).thenReturn(List.of());
		when(remoteGitService.requestApproval("commit-1", "origin"))
			.thenReturn(approval);
		when(approvalService.get("app-2")).thenReturn(approval);
	}

	// ==================== 新测试 8：retry 重绑新 run ====================

	@Test
	void validationRetryRebindsNewRun() {
		DeliveryPipeline pipeline = failedPipelineAtValidation();
		repository.save(pipeline);
		ValidationRun runB = run("run-B", ValidationStatus.SUCCESS);
		stubHappyPath(runB);

		DeliveryPipeline result = service.retryValidation(TASK_ID);

		// pipeline 已重绑到新 run B，且不再 FAILED
		assertEquals("run-B", result.getValidationRunId(), "retry 后必须绑定新 run B");
		assertNotEquals("run-A", result.getValidationRunId());
		assertTrue(result.getStatus() != DeliveryStatus.FAILED,
			"retry 成功后 pipeline 可继续（实际=" + result.getStatus() + " stage="
				+ result.getCurrentStage() + "）");
		// Quality Gate 读取的是 B（A 保留历史未删除）
		verify(qualityGateService).evaluate("run-B");
		verify(validationService).startDelivery("change-1");
	}

	// ==================== 新测试 9：retry 不重跑 Coding/Review/Workspace ====================

	@Test
	void validationRetryDoesNotRerunCoding() {
		DeliveryPipeline pipeline = failedPipelineAtValidation();
		repository.save(pipeline);
		// 新 run B 仍然 FAILED -> pipeline 停在 VALIDATION（绑定已换到 B）
		ValidationRun runB = run("run-B", ValidationStatus.FAILED);
		ExecutionWorkspace workspace = completedWorkspace();
		ChangeSet change = approvedChange();
		when(changeService.getChange("change-1")).thenReturn(Optional.of(change));
		when(executionWorkspaceService.findByTaskId(TASK_ID)).thenReturn(workspace);
		when(validationService.get("run-A")).thenReturn(run("run-A", ValidationStatus.FAILED));
		when(validationService.get("run-B")).thenReturn(runB);
		when(validationService.findReusableDeliveryRun(TASK_ID, "change-1")).thenReturn(null);
		when(validationService.startDelivery("change-1")).thenReturn(runB);

		DeliveryPipeline result = service.retryValidation(TASK_ID);

		assertEquals("run-B", result.getValidationRunId(), "新 run B 已绑定（即使再次失败）");
		assertEquals(DeliveryStatus.FAILED, result.getStatus());
		// Coding / Review / Workspace 全部不重跑
		verify(commitService, never()).commit(anyString());
		verify(changeService, never()).startReview(anyString());
		verify(executionWorkspaceService, never()).ensureReady(any());
	}

	// ==================== 新测试 10：重复 retry 不创建 C ====================

	@Test
	void repeatedValidationRetryDoesNotDuplicate() {
		DeliveryPipeline pipeline = failedPipelineAtValidation();
		repository.save(pipeline);
		ValidationRun runB = run("run-B", ValidationStatus.SUCCESS);
		stubHappyPath(runB);

		DeliveryPipeline first = service.retryValidation(TASK_ID);
		assertEquals("run-B", first.getValidationRunId());

		// 第二次：pipeline 已不再是 FAILED -> 状态机前置拒绝，不创建第三个 run
		IllegalStateException exception = assertThrows(IllegalStateException.class,
			() -> service.retryValidation(TASK_ID));
		assertTrue(exception.getMessage().contains("Only a FAILED"),
			exception.getMessage());
		verify(validationService, times(1)).startDelivery("change-1");
	}
}

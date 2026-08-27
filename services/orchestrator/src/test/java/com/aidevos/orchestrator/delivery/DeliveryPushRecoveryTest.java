package com.aidevos.orchestrator.delivery;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.ci.CiService;
import com.aidevos.orchestrator.commit.CommitRecord;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.commit.InMemoryCommitRepository;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.project.DeliveryMode;
import com.aidevos.orchestrator.project.Project;
import com.aidevos.orchestrator.project.ProjectService;
import com.aidevos.orchestrator.project.ProjectStatus;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.remote.InMemoryRemotePushApprovalRepository;
import com.aidevos.orchestrator.remote.RemoteBranchRecord;
import com.aidevos.orchestrator.remote.RemoteGitService;
import com.aidevos.orchestrator.remote.RemotePushApproval;
import com.aidevos.orchestrator.remote.RemotePushApprovalService;
import com.aidevos.orchestrator.remote.RemotePushApprovalStatus;
import com.aidevos.orchestrator.remote.RemoteStatus;
import com.aidevos.orchestrator.validation.ValidationService;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.workspace.git.GitCommandExecutor;
import com.aidevos.orchestrator.workspace.git.GitPushException;
import com.aidevos.orchestrator.workspace.Workspace;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import com.aidevos.orchestrator.workspace.WorkspaceStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SELF-HOSTING-GATE-BLOCKER-05：CONSUMED approval + 无 SUCCESS push → reconcile 回到
 * PUSHING authority（request 新 approval，不直接 push、不重复 commit）；git remote
 * 命令带 60s timeout，push 失败 RemoteBranchRecord 必须 FAILED 而非永久 PUSHING。
 */
class DeliveryPushRecoveryTest {

	private static final String TASK_ID = "task-1";
	private static final String COMMIT_ID = "commit-1";
	private static final String BRANCH = "ai-dev-os/task/task-1";
	private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

	private InMemoryDeliveryPipelineRepository pipelineRepository;
	private InMemoryCommitRepository commitRepository;
	private AuditService auditService;
	private WorkspaceService workspaceService;
	private GitCommandExecutor gitCommandExecutor;
	private CommitService commitService;
	private RemotePushApprovalService approvalService;
	private RemoteGitService remoteGitService;
	private DeliveryPipelineService pipelineService;
	private PullRequestService pullRequestService;
	private CiService ciService;
	private com.aidevos.orchestrator.remote.InMemoryRemoteRepository remoteRepository;
	private com.aidevos.orchestrator.remote.InMemoryRemotePushApprovalRepository approvalRepository;

	@BeforeEach
	void setUp() {
		pipelineRepository = new InMemoryDeliveryPipelineRepository();
		auditService = new AuditService(new InMemoryAuditRepository());
		workspaceService = mock(WorkspaceService.class);
		Workspace workspace = new Workspace("workspace-1", "project-a", "/tmp/repo",
			BRANCH, WorkspaceStatus.READY, NOW, NOW);
		when(workspaceService.getWorkspace("workspace-1")).thenReturn(Optional.of(workspace));
		gitCommandExecutor = mock(GitCommandExecutor.class);
		when(gitCommandExecutor.listRemotes(anyString()))
			.thenReturn("origin\tfile:///tmp/bare.git (fetch)\n");
		ChangeService changeService = new ChangeService(new InMemoryChangeRepository(),
			workspaceService, auditService);
		commitRepository = new InMemoryCommitRepository();
		commitService = new CommitService(commitRepository, changeService,
			workspaceService, gitCommandExecutor, auditService);
		approvalRepository = new InMemoryRemotePushApprovalRepository();
		approvalService = new RemotePushApprovalService(approvalRepository, auditService);
		remoteRepository = new com.aidevos.orchestrator.remote.InMemoryRemoteRepository();
		remoteGitService = new RemoteGitService(remoteRepository, commitService,
			workspaceService, gitCommandExecutor, auditService, approvalService);
		pullRequestService = mock(PullRequestService.class);
		ciService = mock(CiService.class);
		TaskCenterService taskCenterService = mock(TaskCenterService.class);
		when(taskCenterService.getTask(TASK_ID)).thenReturn(Optional.of(
			new TaskRecord(TASK_ID, "Task 1", "", "project-a")));
		ProjectService projectService = mock(ProjectService.class);
		when(projectService.getProject("project-a")).thenReturn(Optional.of(new Project(
			"project-a", "Project A", "/tmp/repo", "", ProjectStatus.ACTIVE, NOW, NOW,
			null, null, DeliveryMode.REMOTE_REQUIRED)));
		pipelineService = new DeliveryPipelineService(pipelineRepository, changeService,
			mock(ValidationService.class), mock(QualityGateService.class), commitService,
			remoteGitService, approvalService, pullRequestService,
			ciService, auditService,
			taskCenterService, projectService);
		approvalService.setDeliveryPipelineService(pipelineService);
	}

	private CommitRecord successCommit() {
		CommitRecord commit = new CommitRecord(COMMIT_ID, "change-1", TASK_ID, "workspace-1",
			BRANCH, "AI change change-1 for task task-1", NOW);
		commit.markCommitting();
		commit.markSuccess("abc123def");
		commitRepository.save(commit);
		return commit;
	}

	private RemotePushApproval consumedApproval(String id) {
		RemotePushApproval approval = new RemotePushApproval(id, TASK_ID, "workspace-1",
			BRANCH, COMMIT_ID, "abc123def", "origin", "refs/heads/" + BRANCH, NOW);
		approval.approve();
		approval.consume();
		approvalRepository.save(approval);
		return approval;
	}

	private DeliveryPipeline pipelineWith(RemotePushApproval approval, boolean markFailed) {
		commitService.getCommit(COMMIT_ID); // no-op warm
		DeliveryPipeline pipeline = new DeliveryPipeline(TASK_ID, NOW);
		pipeline.bindChangeSet("change-1");
		pipeline.bindExecutionWorkspace("workspace-1");
		pipeline.bindCommit(COMMIT_ID);
		pipeline.bindApproval(approval.getApprovalId());
		pipeline.advanceTo(DeliveryStage.WAITING_REMOTE_PUSH_APPROVAL);
		if (markFailed) {
			pipeline.markFailed(DeliveryFailureClass.RECOVERABLE, "Remote push interrupted");
		}
		pipelineRepository.save(pipeline);
		return pipeline;
	}

	/** 1. CONSUMED + 无 SUCCESS push → reconcile 到 PUSHING（不再 FAILED 短路） */
	@Test
	void consumedApprovalWithoutSuccessfulPushReconcilesToPushing() {
		successCommit();
		RemotePushApproval consumed = consumedApproval("approval-old");
		// 残留 PUSHING remote-branch（从未成功）
		RemoteBranchRecord stuck = new RemoteBranchRecord("remote-stuck", TASK_ID,
			"workspace-1", COMMIT_ID, BRANCH, "origin", "file:///tmp/bare.git", NOW);
		stuck.markPushing();
		remoteRepository.save(stuck);
		DeliveryPipeline pipeline = pipelineWith(consumed, false);

		DeliveryPipeline result = pipelineService.advance(TASK_ID);

		assertNotEquals(DeliveryStatus.FAILED, result.getStatus(),
			"CONSUMED + 无 SUCCESS push 不得再判 FAILED");
		assertEquals(DeliveryStatus.WAITING_APPROVAL, result.getStatus(),
			"应进入 PUSHING authority → 新 approval 等待人工审批");
		assertNotEquals("approval-old", result.getRemotePushApprovalId(),
			"旧 CONSUMED approval 不复用，必须 request 新 approval");
		RemotePushApproval fresh = approvalService.get(result.getRemotePushApprovalId());
		assertEquals(RemotePushApprovalStatus.PENDING, fresh.getStatus());
	}

	/** 2. PUSHING + CONSUMED → request 新 approval（PENDING）→ 不直接 push */
	@Test
	void pushingWithConsumedApprovalRequestsFreshApproval() {
		successCommit();
		RemotePushApproval consumed = consumedApproval("approval-old");
		DeliveryPipeline pipeline = pipelineWith(consumed, false);

		pipelineService.advance(TASK_ID);

		verify(gitCommandExecutor, never()).push(anyString(), anyString(), anyString());
		RemotePushApproval fresh = approvalService.get(
			pipelineService.get(TASK_ID).getRemotePushApprovalId());
		assertEquals(RemotePushApprovalStatus.PENDING, fresh.getStatus(),
			"新 approval 必须 PENDING 等待人工批准，不绕过人工 Gate");
		assertNotEquals("approval-old", fresh.getApprovalId());
	}

	/** 3. git push 超时抛出证据异常 → Pipeline/RemoteBranch FAILED 且可安全恢复 */
	@Test
	void gitPushTimeoutTerminatesAndMarksFailure() {
		successCommit();
		CommandExecutor commandExecutor = mock(CommandExecutor.class);
		CommandResult timeout = new CommandResult();
		timeout.setSuccess(false);
		timeout.setExitCode(-1);
		timeout.setError("Command timed out after PT60S");
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(timeout);
		com.aidevos.orchestrator.workspace.git.ProcessGitCommandExecutor processGit =
			new com.aidevos.orchestrator.workspace.git.ProcessGitCommandExecutor(commandExecutor);

		// GitCommandExecutor.push 的唯一失败契约：抛出携带真实命令证据的异常。
		GitPushException timeoutFailure = assertThrows(GitPushException.class,
			() -> processGit.push("/tmp/repo", "origin", BRANCH));

		assertEquals(-1, timeoutFailure.getExitCode());
		assertEquals(Duration.ofSeconds(60), timeoutFailure.getTimeout());
		assertTrue(timeoutFailure.getError().contains("Command timed out after PT60S"));
		assertTrue(timeoutFailure.getMessage().contains("Command timed out after PT60S"));
		ArgumentCaptor<CommandOptions> captor = ArgumentCaptor.forClass(CommandOptions.class);
		verify(commandExecutor).execute(captor.capture());
		assertEquals(Duration.ofSeconds(60), captor.getValue().getTimeout(),
			"remote push 必须带 60s 超时");
		assertEquals(List.of("git", "push", "origin", BRANCH), captor.getValue().getCommand());

		// 同一异常穿过正式 Pipeline：失败停在 Remote Push，不推进 PR/CI。
		when(gitCommandExecutor.push(anyString(), anyString(), anyString()))
			.thenThrow(new GitPushException(-1, "Command timed out after PT60S",
				Duration.ofSeconds(60)));
		RemotePushApproval approved = new RemotePushApproval("approval-push", TASK_ID,
			"workspace-1", BRANCH, COMMIT_ID, "abc123def", "origin",
			"refs/heads/" + BRANCH, NOW);
		approved.approve();
		approvalRepository.save(approved);
		pipelineWith(approved, false);

		DeliveryPipeline failed = pipelineService.advance(TASK_ID);

		assertEquals(DeliveryStatus.FAILED, failed.getStatus());
		assertEquals(DeliveryFailureClass.TRANSIENT, failed.getFailureClass(),
			"push timeout 应分类为可恢复的瞬时失败");
		assertTrue(failed.getFailureReason().contains("Remote push failed"));
		assertTrue(failed.getFailureReason().contains("Command timed out after PT60S"),
			"Pipeline 必须保留 push 的真实错误证据");
		RemoteBranchRecord record = remoteGitService.getByTask(TASK_ID).stream()
			.filter(candidate -> candidate.getCommitId().equals(COMMIT_ID))
			.findFirst().orElseThrow();
		assertEquals(RemoteStatus.FAILED, record.getStatus(),
			"push 失败必须 FAILED，绝不永久 PUSHING");
		assertEquals(COMMIT_ID, failed.getCommitId());
		assertEquals(1, commitService.getCommitsByTask(TASK_ID).size(),
			"push 失败不得重复 Commit");
		assertTrue(failed.getPullRequestId().isBlank(), "push 失败不得推进 PR");
		assertTrue(failed.getCiRunId().isBlank(), "push 失败不得推进 CI");
		verifyNoInteractions(pullRequestService, ciService);

		DeliveryPipeline resumed = pipelineService.resumeFromFailure(TASK_ID);
		assertEquals(DeliveryStatus.WAITING_APPROVAL, resumed.getStatus(),
			"恢复入口应申请新的 remote push approval");
		assertEquals(COMMIT_ID, resumed.getCommitId(), "恢复必须复用已有 Commit");
		assertEquals(1, commitService.getCommitsByTask(TASK_ID).size(),
			"恢复不得重复 Commit");
	}

	/** 4. 历史中断形态：resume → 复用已有 commit → 新 approval → 不重复 commit/push */
	@Test
	void historicalInterruptedPushResume() {
		successCommit();
		RemotePushApproval consumed = consumedApproval("approval-old");
		DeliveryPipeline pipeline = pipelineWith(consumed, true);
		assertEquals(DeliveryStatus.FAILED, pipeline.getStatus());

		DeliveryPipeline resumed = pipelineService.resumeFromFailure(TASK_ID);

		assertEquals(DeliveryStatus.WAITING_APPROVAL, resumed.getStatus(),
			"resume 后应到新 approval 等待，而非重复 commit/push");
		assertEquals(COMMIT_ID, resumed.getCommitId(), "已有 commit 必须复用");
		verify(gitCommandExecutor, never()).push(anyString(), anyString(), anyString());
		assertNotEquals("approval-old", resumed.getRemotePushApprovalId(),
			"旧 approval 不复用");
		RemotePushApproval fresh = approvalService.get(resumed.getRemotePushApprovalId());
		assertEquals(RemotePushApprovalStatus.PENDING, fresh.getStatus());
	}
}

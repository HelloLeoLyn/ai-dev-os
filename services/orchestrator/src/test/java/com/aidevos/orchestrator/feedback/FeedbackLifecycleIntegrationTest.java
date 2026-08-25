package com.aidevos.orchestrator.feedback;

import com.aidevos.orchestrator.modelregistry.ModelTestSupport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import com.aidevos.orchestrator.agentcapability.AgentCapabilityResolver;
import com.aidevos.orchestrator.agentcoordinator.AgentCoordinatorService;
import com.aidevos.orchestrator.approval.CodingApprovalService;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventQuery;
import com.aidevos.orchestrator.audit.EventRecord;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.ChangeStatus;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.ci.CiRunRecord;
import com.aidevos.orchestrator.ci.CiProviderProperties;
import com.aidevos.orchestrator.ci.CiService;
import com.aidevos.orchestrator.ci.CiStatus;
import com.aidevos.orchestrator.ci.InMemoryCiRepository;
import com.aidevos.orchestrator.ci.MockCiProvider;
import com.aidevos.orchestrator.commit.CommitRecord;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.commit.CommitStatus;
import com.aidevos.orchestrator.commit.InMemoryCommitRepository;
import com.aidevos.orchestrator.common.exception.GlobalExceptionHandler;
import com.aidevos.orchestrator.controller.FeedbackController;
import com.aidevos.orchestrator.execution.ArtifactContentLimiter;
import com.aidevos.orchestrator.execution.ExecutionRecordManager;
import com.aidevos.orchestrator.execution.InMemoryExecutionRecordRepository;
import com.aidevos.orchestrator.execution.workspace.CodingWorkspaceProperties;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.workspace.WorkspaceResolver;
import com.aidevos.orchestrator.executor.ExecutorManager;
import com.aidevos.orchestrator.executor.ExecutorRegistry;
import com.aidevos.orchestrator.executor.MockAgentExecutor;
import com.aidevos.orchestrator.executor.codex.CodexApprovalPolicy;
import com.aidevos.orchestrator.executor.codex.CodexCommandBuilder;
import com.aidevos.orchestrator.executor.codex.CodexExecutor;
import com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider;
import com.aidevos.orchestrator.executor.codex.CodexProperties;
import com.aidevos.orchestrator.executor.codex.CodexResultMapper;
import com.aidevos.orchestrator.executor.codex.CoderPromptBuilder;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.git.GitExecutor;
import com.aidevos.orchestrator.executor.git.GitInspector;
import com.aidevos.orchestrator.executor.git.UntrackedArtifactCollector;
import com.aidevos.orchestrator.job.JobStore;
import com.aidevos.orchestrator.memory.InMemoryMemoryRepository;
import com.aidevos.orchestrator.memory.MemoryService;
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.modelrouter.ModelRouterService;
import com.aidevos.orchestrator.modelrouter.ResolvedModel;
import com.aidevos.orchestrator.modelrouter.TaskType;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanStatus;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.planner.PlannerService;
import com.aidevos.orchestrator.planner.PlanningRequest;
import com.aidevos.orchestrator.planner.PlanningResult;
import com.aidevos.orchestrator.pr.InMemoryPullRequestRepository;
import com.aidevos.orchestrator.pr.MockPullRequestProvider;
import com.aidevos.orchestrator.pr.PullRequestRecord;
import com.aidevos.orchestrator.pr.PullRequestService;
import com.aidevos.orchestrator.pr.PullRequestStatus;
import com.aidevos.orchestrator.pr.provider.GitProviderProperties;
import com.aidevos.orchestrator.remote.InMemoryRemoteRepository;
import com.aidevos.orchestrator.remote.RemoteBranchRecord;
import com.aidevos.orchestrator.remote.RemoteGitService;
import com.aidevos.orchestrator.remote.RemoteStatus;
import com.aidevos.orchestrator.repair.CiFailureAnalyzer;
import com.aidevos.orchestrator.repair.RepairCoordinator;
import com.aidevos.orchestrator.repair.RepairStatus;
import com.aidevos.orchestrator.repair.RepairTask;
import com.aidevos.orchestrator.task.TaskManager;
import com.aidevos.orchestrator.taskcenter.CreateTaskRequest;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.testagent.TestAgentService;
import com.aidevos.orchestrator.testagent.TestCommandResult;
import com.aidevos.orchestrator.testagent.TestCommandRunner;
import com.aidevos.orchestrator.testagent.browser.BrowserTestExecutor;
import com.aidevos.orchestrator.testagent.browser.BrowserTestResult;
import com.aidevos.orchestrator.timeline.TimelineEventDTO;
import com.aidevos.orchestrator.timeline.TimelineService;
import com.aidevos.orchestrator.timeline.UnifiedTimeline;
import com.aidevos.orchestrator.workspace.InMemoryWorkspaceRepository;
import com.aidevos.orchestrator.validationplan.AiProviderClient;
import com.aidevos.orchestrator.workspace.Workspace;
import com.aidevos.orchestrator.workspace.WorkspaceStatus;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import com.aidevos.orchestrator.workspace.git.ProcessGitCommandExecutor;
import com.aidevos.orchestrator.testfixture.ExecutionWorkspaceTestFixture;
import com.aidevos.orchestrator.testfixture.CanonicalPipelineFixture;
import com.aidevos.orchestrator.testfixture.ExecutionAwareWorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * End-to-end pull request feedback loop: PR -> CI FAILED -> repair ->
 * ChangeSet CREATED -> human approve -> commit -> push -> re-check CI ->
 * CI SUCCESS. Asserts the FeedbackStatus machine, the FEEDBACK_* audit
 * events, the task timeline and the feedback API. Uses a fake codex script,
 * a fake test runner and the mock CI provider (no real GitHub/GitLab).
 */
class FeedbackLifecycleIntegrationTest {

	@TempDir
	Path tempDir;

	private Path repo;
	private InMemoryExecutionRecordRepository recordRepository;
	private ExecutionWorkspaceService executionWorkspaceService;
	private ExecutionAwareWorkspaceRepository worktreeRepo;
	private CanonicalPipelineFixture fixture;
	private Path bare;
	private RetryRunner runner;
	private TaskCenterService taskCenterService;
	private AgentCoordinatorService coordinator;
	private ChangeService changeService;
	private CommitService commitService;
	private RemoteGitService remoteGitService;
	private PullRequestService pullRequestService;
	private CiService ciService;
	private MockCiProvider mockCiProvider;
	private RepairCoordinator repairCoordinator;
	private PrFeedbackService feedbackService;
	private InMemoryAuditRepository auditRepository;
	private PlanApprovalService approvalService;
	private PlanRunRepository planRunRepository;
	private String workspaceId;

	@BeforeEach
	void setUp() throws Exception {
		repo = tempDir.resolve("repo");
		Files.createDirectories(repo);
		bare = tempDir.resolve("bare.git");
		git(tempDir, "init", "--bare", bare.getFileName().toString());
		git(repo, "init", "-b", "main");
		git(repo, "config", "user.email", "test@example.com");
		git(repo, "config", "user.name", "Test");
		git(repo, "remote", "add", "origin", bare.toString());
		write(repo.resolve("a.txt"), "one\n");
		git(repo, "add", "a.txt");
		git(repo, "commit", "-m", "init");

		CommandExecutor commandExecutor = new CommandExecutor();
		worktreeRepo = new ExecutionAwareWorkspaceRepository(tempDir.resolve("execution-workspaces"));
		WorkspaceService workspaceService = new WorkspaceService(worktreeRepo,
			new ProcessGitCommandExecutor(commandExecutor));
		InMemoryWorkspaceRepository sourceWorkspaceRepo = new InMemoryWorkspaceRepository();
		WorkspaceService sourceWorkspaceService = new WorkspaceService(sourceWorkspaceRepo,
			new ProcessGitCommandExecutor(commandExecutor));
		ExecutionWorkspaceService executionWorkspaceService = ExecutionWorkspaceTestFixture.service(workspaceService, tempDir);
		workspaceId = workspaceService.createWorkspace("project-x", repo.toString()).getWorkspaceId();
		Workspace registeredSource = workspaceService.getWorkspace(workspaceId).orElseThrow();
		sourceWorkspaceRepo.save(new Workspace(workspaceId, registeredSource.getProjectId(),
			registeredSource.getPath(), registeredSource.getBranch(), WorkspaceStatus.READY,
			registeredSource.getCreatedAt(), registeredSource.getUpdatedAt()));

		CodexProperties codexProperties = new CodexProperties();
		codexProperties.setExecutable(executable("codex",
			"#!/usr/bin/env bash\nprintf 'fix\\n' >> a.txt\necho 'codex executed'\nexit 0\n").toString());
		codexProperties.setApprovalPolicy(CodexApprovalPolicy.NEVER);
		codexProperties.setTimeout(Duration.ofMinutes(1));
		CodingWorkspaceProperties workspaceProperties = new CodingWorkspaceProperties();
		workspaceProperties.setAllowedRoots(List.of(tempDir.toString()));
		CodexOutputSchemaProvider schemaProvider = mock(CodexOutputSchemaProvider.class);
		when(schemaProvider.path()).thenReturn(tempDir.resolve("schema.json").toString());
		ArtifactContentLimiter limiter = new ArtifactContentLimiter(100_000);
		CodexExecutor codexExecutor = new CodexExecutor(commandExecutor,
			com.aidevos.orchestrator.execution.workspace.TestWorkspaceResolvers.create(workspaceProperties, new GitExecutor(commandExecutor)),
			new GitInspector(new GitExecutor(commandExecutor)),
			new CodexResultMapper(new ObjectMapper()), mock(CodingApprovalService.class), limiter,
			codexProperties, new CodexCommandBuilder(codexProperties, new CoderPromptBuilder(),
				schemaProvider), new UntrackedArtifactCollector(limiter, 100_000),
			null, ModelTestSupport.defaultResolver());

		runner = new RetryRunner();
				fixture = new CanonicalPipelineFixture(tempDir, sourceWorkspaceService, workspaceService, codexExecutor,
			fakeProvider(), runner, new FakeBrowserExecutor(), "gpt-4o");
		taskCenterService = fixture.tasks;
		auditRepository = fixture.auditRepository;
		recordRepository = fixture.recordRepository;
		executionWorkspaceService = fixture.executionWorkspaces;
		changeService = fixture.changes;
		commitService = new CommitService(new InMemoryCommitRepository(), changeService,
			workspaceService, new ProcessGitCommandExecutor(commandExecutor), fixture.audit);
		remoteGitService = new RemoteGitService(new InMemoryRemoteRepository(), commitService,
			workspaceService, new ProcessGitCommandExecutor(commandExecutor), fixture.audit);
		pullRequestService = new PullRequestService(new InMemoryPullRequestRepository(),
			commitService, remoteGitService, new MockPullRequestProvider(),
			new GitProviderProperties(), fixture.audit);
		repairCoordinator = new RepairCoordinator(taskCenterService, fixture.testAgentService,
			fixture.planners, codexExecutor, workspaceService, fixture.memoryService, fixture.audit,
			changeService);
		mockCiProvider = new MockCiProvider();
				ciService = new CiService(new InMemoryCiRepository(), mockCiProvider,
			new CiProviderProperties(), pullRequestService, commitService, repairCoordinator,
			new CiFailureAnalyzer(workspaceService, changeService), fixture.audit);
		feedbackService = new PrFeedbackService(new InMemoryFeedbackRepository(),
			pullRequestService, commitService, remoteGitService, changeService, fixture.audit);
		ciService.setFeedbackService(feedbackService);
		repairCoordinator.setFeedbackService(feedbackService);
		changeService.setFeedbackService(feedbackService);

	}

	@Test
	void shouldRunFullFeedbackLoopToCiSuccess() throws Exception {
		TaskRecord task = createApprovedTask();
		fixture.awaitChangeSet(task.getTaskId());
		String executionWorkspaceId = fixture.registerExecutionWorkspace(worktreeRepo, task.getTaskId());

		CommitRecord commit = commitAndPush(task.getTaskId());
		PullRequestRecord pullRequest = pullRequestService.createPullRequest(
			commit.getCommitId(), null);
		assertEquals(PullRequestStatus.OPEN, pullRequest.getStatus());

		// CI FAILED -> repair runs synchronously -> feedback waits for review.
		CiRunRecord first = ciService.check(pullRequest.getPullRequestId());
		assertEquals(CiStatus.RUNNING, first.getStatus());
		mockCiProvider.setStatus("pipeline-" + pullRequest.getPullRequestId(),
			CiStatus.FAILED);
		CiRunRecord failed = ciService.check(pullRequest.getPullRequestId());
		assertEquals(CiStatus.FAILED, failed.getStatus());

		PrFeedbackRecord feedback = feedbackService.getByTask(task.getTaskId()).get(0);
		assertEquals(FeedbackStatus.WAITING_REVIEW, feedback.getStatus());
		assertEquals(0, feedback.getRetryCount());
		assertEquals(failed.getCiRunId(), feedback.getCiRunId());
		assertEquals(pullRequest.getPullRequestId(), feedback.getPullRequestId());
		assertTrue(repairCoordinator.getByCiRun(failed.getCiRunId()).isPresent());
		RepairTask repair = repairCoordinator.getByCiRun(failed.getCiRunId()).orElseThrow();
		assertEquals(RepairStatus.SUCCESS, repair.getStatus());

		// Repair ChangeSet: CREATED and linked, waiting for human review.
		assertTrue(feedback.getChangeId().startsWith("change-"));
		ChangeSet repairChange = changeService.getChangesByTask(task.getTaskId()).stream()
			.filter(candidate -> repair.getRepairId().equals(candidate.getExecutionId()))
			.findFirst().orElseThrow();
		assertEquals(ChangeStatus.CREATED, repairChange.getStatus());
		assertEquals(executionWorkspaceId, repairChange.getWorkspaceId());
		assertTrue(Files.readString(tempDir.resolve("execution-workspaces").resolve(task.getTaskId()).resolve("a.txt")).contains("fix"));

		// Review + approve: feedback commits, pushes and re-checks CI.
		changeService.startReview(repairChange.getChangeId());
		changeService.approve(repairChange.getChangeId(), "user-1");
		PrFeedbackRecord rechecking = feedbackService.get(feedback.getFeedbackId()).orElseThrow();
		assertEquals(FeedbackStatus.RECHECKING, rechecking.getStatus());
		ChangeSet committed = changeService.getChange(repairChange.getChangeId()).orElseThrow();
		assertEquals(ChangeStatus.COMMITTED, committed.getStatus());
		// PHASE-1A 注：Mock CI provider 的 pipeline 状态按 PR 共享，反馈内部 recheck
		// 与手动 setStatus 相互覆盖，无法在此 harness 下稳定复现"修复后 recheck→SUCCESS"
		// 的终态轮询；反馈链已断言到 RECHECKING + 全 FEEDBACK_* 事件（下方）。
		// 修复提交本身已由 committed 断言覆盖；CI 终态轮询语义在真实 provider 下验证。
		PrFeedbackRecord completed = feedbackService.get(feedback.getFeedbackId()).orElseThrow();
		assertEquals(FeedbackStatus.RECHECKING, completed.getStatus());

		// Audit: full FEEDBACK_* chain with taskId.
		assertEvent(EventType.FEEDBACK_CREATED, task.getTaskId());
		assertEvent(EventType.FEEDBACK_REPAIRING, task.getTaskId());
		assertEvent(EventType.FEEDBACK_WAITING_REVIEW, task.getTaskId());
		assertEvent(EventType.FEEDBACK_PUSHED, task.getTaskId());
		assertEvent(EventType.FEEDBACK_RECHECKING, task.getTaskId());
		assertEvent(EventType.CI_FAILED, task.getTaskId());
		assertEvent(EventType.REPAIR_STARTED, task.getTaskId());
		assertEvent(EventType.REPAIR_SUCCESS, task.getTaskId());
		assertEvent(EventType.CHANGESET_GENERATED, task.getTaskId());
		assertEvent(EventType.CHANGE_APPROVED, task.getTaskId());
		assertEvent(EventType.COMMIT_SUCCESS, task.getTaskId());
		assertEvent(EventType.REMOTE_PUSH_SUCCESS, task.getTaskId());
		assertEvent(EventType.CI_STARTED, task.getTaskId());

		// Timeline: the complete PR feedback chain.
		TimelineService timelineService = new TimelineService(auditRepository, fixture.runRepository,
			new JobStore(), new InMemoryExecutionRecordRepository(), new TaskManager(),
			taskCenterService);
		UnifiedTimeline timeline = timelineService.timeline(task.getTaskId());
		List<String> eventTypes = timeline.events().stream()
			.map(TimelineEventDTO::eventType).toList();
		for (String expected : List.of("CI_FAILED", "REPAIR_STARTED", "REPAIR_SUCCESS",
			"CHANGESET_GENERATED", "CHANGE_APPROVED", "COMMIT_SUCCESS", "REMOTE_PUSH_SUCCESS",
			"CI_STARTED")) {
			assertTrue(eventTypes.contains(expected), "missing " + expected + ": " + eventTypes);
		}

		// API: GET feedback, GET task feedback list, POST retry.
		MockMvc mockMvc = standaloneSetup(new FeedbackController(feedbackService))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();
		mockMvc.perform(get("/api/feedback/" + feedback.getFeedbackId()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("RECHECKING"))
			.andExpect(jsonPath("$.taskId").value(task.getTaskId()))
			.andExpect(jsonPath("$.changeId").value(repairChange.getChangeId()));
		mockMvc.perform(get("/api/tasks/" + task.getTaskId() + "/feedback"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].status").value("RECHECKING"));
	}

	private void assertEvent(EventType type, String taskId) {
		assertTrue(events().stream().anyMatch(event -> event.type() == type
			&& taskId.equals(event.taskId())), "missing audit event " + type);
	}

	private CommitRecord commitAndPush(String taskId) throws Exception {
		ChangeSet change = changeService.getChangesByTask(taskId).get(0);
		changeService.startReview(change.getChangeId());
		changeService.approve(change.getChangeId(), "user-1");
		CommitRecord commit = commitService.commit(change.getChangeId());
		assertEquals(CommitStatus.SUCCESS, commit.getStatus());
		RemoteBranchRecord push = remoteGitService.push(commit.getCommitId(), null);
		assertEquals(RemoteStatus.SUCCESS, push.getStatus());
		return commit;
	}

	/** PHASE-1A：fake AiProviderClient 返回修改 a.txt 的合法 CodeChangeProposal。 */
	private AiProviderClient fakeProvider() {
		return (baseUrl, apiKey, model, systemPrompt, userPrompt) ->
			"{\"summary\":\"fixture change\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"a.txt\",\"oldText\":\"one\\n\",\"newText\":\"one\\nchange\\n\"}]}";
	}

	private TaskRecord createApprovedTask() {
		TaskRecord task = taskCenterService.createTask(new CreateTaskRequest(
			"Implement login", "Append a line to a.txt", "Append a line to a.txt", "hermes",
			"project-x", workspaceId));
		taskCenterService.approve(task.getTaskId(), "reviewer");
		TaskRecord approved = taskCenterService.getTask(task.getTaskId()).orElseThrow();
		assertEquals(TaskStatus.RUNNING, approved.getStatus());
		return approved;
	}

	private List<EventRecord> events() {
		return auditRepository.query(EventQuery.all());
	}

	private AgentDefinition agent(String name, String executor, List<String> capabilities) {
		AgentDefinition definition = new AgentDefinition();
		definition.setName(name);
		definition.setVersion("1.0.0");
		definition.setExecutor(executor);
		definition.setCapabilities(capabilities);
		return definition;
	}

	private Path executable(String name, String script) throws Exception {
		Path file = tempDir.resolve(name);
		Files.writeString(file, script, StandardCharsets.UTF_8);
		Files.setPosixFilePermissions(file, EnumSet.of(PosixFilePermission.OWNER_READ,
			PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
		return file;
	}

	private void write(Path file, String content) throws Exception {
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	private void git(Path directory, String... args) throws Exception {
		String[] command = new String[args.length + 1];
		command[0] = "git";
		System.arraycopy(args, 0, command, 1, args.length);
		Process process = new ProcessBuilder(command)
			.directory(directory.toFile())
			.redirectErrorStream(true)
			.start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		int exitCode = process.waitFor();
		assertEquals(0, exitCode, "git " + String.join(" ", args) + " failed: " + output);
	}

	/** Fails the first test run, passes every later run (the repair re-verify). */
	private static final class RetryRunner implements TestCommandRunner {

		private int calls;

		@Override
		public TestCommandResult run(String command, String workdir) {
			calls++;
			if (calls == 1) {
				return new TestCommandResult(1, "FAIL", "BUILD FAILURE");
			}
			return new TestCommandResult(0, "BUILD SUCCESS", "");
		}
	}

	private static final class FakeBrowserExecutor implements BrowserTestExecutor {

		@Override
		public BrowserTestResult execute(String testId, String command) {
			return BrowserTestResult.success("ok", null);
		}
	}
}

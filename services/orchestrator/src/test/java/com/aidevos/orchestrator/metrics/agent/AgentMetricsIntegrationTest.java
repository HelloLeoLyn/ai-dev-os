package com.aidevos.orchestrator.metrics.agent;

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
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.ChangeStatus;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.common.exception.GlobalExceptionHandler;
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
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.memory.InMemoryMemoryRepository;
import com.aidevos.orchestrator.memory.MemoryService;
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
import com.aidevos.orchestrator.repair.RepairCoordinator;
import com.aidevos.orchestrator.taskcenter.CreateTaskRequest;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.testagent.TestAgentService;
import com.aidevos.orchestrator.testagent.TestCommandResult;
import com.aidevos.orchestrator.testagent.TestCommandRunner;
import com.aidevos.orchestrator.testagent.browser.BrowserTestExecutor;
import com.aidevos.orchestrator.testagent.browser.BrowserTestResult;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * End-to-end agent observability: Task -> Agent Execution -> Metrics -> API.
 * A closed-loop coding task runs a fake codex CLI, then the metrics service
 * aggregates the execution and the change review outcome, and the metrics API
 * serves both agent and task statistics.
 */
class AgentMetricsIntegrationTest {

	@TempDir
	Path tempDir;

	private Path repo;
	private InMemoryExecutionRecordRepository recordRepository;
	private ExecutionWorkspaceService executionWorkspaceService;
	private ExecutionAwareWorkspaceRepository worktreeRepo;
	private CanonicalPipelineFixture fixture;
	private InMemoryAuditRepository auditRepository;
	private com.aidevos.orchestrator.repair.RepairCoordinator repairCoordinator;
	private TaskCenterService taskCenterService;
	private AgentCoordinatorService coordinator;
	private ChangeService changeService;
	private AgentMetricsService agentMetricsService;
	private AgentManager agentManager;
	private PlanApprovalService approvalService;
	private PlanRunRepository planRunRepository;
	private String workspaceId;

	@BeforeEach
	void setUp() throws Exception {
		repo = tempDir.resolve("repo");
		Files.createDirectories(repo);
		git(repo, "init", "-b", "main");
		git(repo, "config", "user.email", "test@example.com");
		git(repo, "config", "user.name", "Test");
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
			"#!/usr/bin/env bash\nprintf 'change\\n' >> a.txt\necho 'codex executed'\nexit 0\n").toString());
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

				fixture = new CanonicalPipelineFixture(tempDir, sourceWorkspaceService, workspaceService, codexExecutor,
			fakeProvider(), new FakeRunner(), new FakeBrowserExecutor(), "gpt-4o");
		taskCenterService = fixture.tasks;
		auditRepository = fixture.auditRepository;
		recordRepository = fixture.recordRepository;
		executionWorkspaceService = fixture.executionWorkspaces;
		changeService = fixture.changes;
		repairCoordinator = new RepairCoordinator(taskCenterService,
			fixture.testAgentService, fixture.planners, codexExecutor, workspaceService, fixture.memoryService,
			fixture.audit, changeService);
		AgentManager metricsAgents = new AgentManager();
		com.aidevos.orchestrator.model.AgentDefinition coderDef =
			new com.aidevos.orchestrator.model.AgentDefinition();
		coderDef.setName("coder"); coderDef.setExecutor("codex"); coderDef.setEnabled(true);
		coderDef.setCapabilities(java.util.List.of("coding", "git"));
		metricsAgents.register(coderDef);
		agentMetricsService = new AgentMetricsService(
			new ExecutionRecordManager(recordRepository, fixture.audit), metricsAgents,
			fixture.audit, repairCoordinator, changeService, taskCenterService);


	}

	@Test
	void shouldExposeAgentAndTaskMetricsAfterClosedLoop() throws Exception {
		TaskRecord task = createApprovedTask();
		fixture.awaitChangeSet(task.getTaskId());
		String executionWorkspaceId = fixture.registerExecutionWorkspace(worktreeRepo, task.getTaskId());

		// Agent metrics: coder executed successfully with a measurable duration.
		AgentMetrics coder = agentMetricsService.listAgentMetrics().stream()
			.filter(metrics -> "coder".equals(metrics.agentId()))
			.findFirst().orElseThrow();
		assertTrue(coder.taskCount() >= 1);
		assertTrue(coder.successCount() >= 1);
		assertEquals(0, coder.failedCount());
		assertEquals(0, coder.repairCount());
		assertNotNull(coder.lastExecutedAt());

		// Task metrics: executions + the change set from the coding step.
		TaskExecutionMetrics taskMetrics = agentMetricsService.getTaskMetrics(task.getTaskId());
		assertEquals(TaskStatus.RUNNING.name(), taskMetrics.taskStatus()); // PHASE-1A：delivery-bound 任务在 Delivery COMPLETE 前保持 RUNNING
		assertTrue(taskMetrics.executionCount() >= 1);
		assertTrue(taskMetrics.successCount() >= 1);
		assertEquals(1, taskMetrics.changeCount());
		assertEquals(0, taskMetrics.approvedChanges());

		// Review the change: pass rate becomes 1.0.
		ChangeSet change = changeService.getChangesByTask(task.getTaskId()).get(0);
		changeService.startReview(change.getChangeId());
		changeService.approve(change.getChangeId(), "user-1");
		assertEquals(ChangeStatus.APPROVED, changeService.getChange(change.getChangeId())
			.orElseThrow().getStatus());
		TaskExecutionMetrics reviewed = agentMetricsService.getTaskMetrics(task.getTaskId());
		assertEquals(1, reviewed.approvedChanges());
		assertEquals(1.0, reviewed.reviewPassRate());

		// API: standalone MockMvc against the real controller + service.
		MockMvc mockMvc = standaloneSetup(new AgentMetricsController(agentMetricsService))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();
		mockMvc.perform(get("/api/metrics/agents"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.agentId == 'coder')].successCount")
				.value(org.hamcrest.Matchers.hasItem(1)));
		mockMvc.perform(get("/api/metrics/agents/coder"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.metrics.agentId").value("coder"));
		mockMvc.perform(get("/api/metrics/tasks/" + task.getTaskId()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.taskStatus").value("RUNNING"))
			.andExpect(jsonPath("$.reviewPassRate").value(1.0));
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

	private static final class FakeRunner implements TestCommandRunner {

		@Override
		public TestCommandResult run(String command, String workdir) {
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

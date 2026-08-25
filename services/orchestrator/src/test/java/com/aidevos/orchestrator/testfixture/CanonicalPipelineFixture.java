package com.aidevos.orchestrator.testfixture;

import java.nio.file.Path;
import java.time.Clock;

import com.aidevos.orchestrator.agent.AgentResolver;
import com.aidevos.orchestrator.agent.AgentSelector;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ExecutionCompletionHandoffService;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.execution.ExecutionEngine;
import com.aidevos.orchestrator.execution.ExecutionRecordManager;
import com.aidevos.orchestrator.planner.replan.FailureClassifier;
import com.aidevos.orchestrator.execution.InMemoryExecutionAttemptRepository;
import com.aidevos.orchestrator.execution.InMemoryExecutionRecordRepository;
import com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository;
import com.aidevos.orchestrator.execution.workspace.CodingWorkspaceProperties;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.workspace.InMemoryExecutionWorkspaceRepository;
import com.aidevos.orchestrator.executor.ExecutorManager;
import com.aidevos.orchestrator.executor.ExecutorRegistry;
import com.aidevos.orchestrator.executor.MockAgentExecutor;
import com.aidevos.orchestrator.executor.codex.CodexExecutor;
import com.aidevos.orchestrator.executor.structured.StructuredGenerationExecutor;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.job.JobService;
import com.aidevos.orchestrator.job.JobStore;
import com.aidevos.orchestrator.job.JobWorker;
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.modelregistry.ModelResolver;
import com.aidevos.orchestrator.operation.DeterministicOperationExecutor;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanSnapshotFactory;
import com.aidevos.orchestrator.plan.PlanStatus;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.PlanValidator;
import com.aidevos.orchestrator.plan.AgentAssignment;
import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.ExpectedArtifact;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.RetryPolicy;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.plan.StepStatus;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.approval.PlanApprovalStore;
import com.aidevos.orchestrator.plan.run.InMemoryPlanRunRepository;
import com.aidevos.orchestrator.plan.schedule.PlanScheduler;
import com.aidevos.orchestrator.plan.schedule.StepTaskFactory;
import com.aidevos.orchestrator.planner.PlanningRequest;
import com.aidevos.orchestrator.planner.PlanningResult;
import com.aidevos.orchestrator.planner.PlannerService;
import com.aidevos.orchestrator.planner.replan.ReplanRequestService;
import com.aidevos.orchestrator.planner.replan.ReplanRequestStore;
import com.aidevos.orchestrator.taskcenter.InMemoryTaskRepository;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.validationplan.AiProviderClient;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PHASE-1A canonical pipeline test fixture.
 *
 * Wires the唯一主链（TaskCenterService → PlanScheduler → JobService/JobWorker →
 * ExecutionEngine → Executor/Tool）with real components (in-memory repos, real
 * PlanApprovalService, real PlanScheduler) plus the ExecutionWorkspace /
 * Review / ChangeSet handoff chain. The PlannerService is mocked to return a
 * fixed plan so tests control the step contract; AI steps run through
 * StructuredGenerationExecutor against the injected fake AiProviderClient and
 * workspace changes are applied by the deterministic patch tool.
 *
 * The fixture never uses CollaborationPlan or ExecutionGraph execution.
 */
public final class CanonicalPipelineFixture implements AutoCloseable {

	public final InMemoryAuditRepository auditRepository;
	public final AuditService audit;
	public final InMemoryTaskRepository taskRepository;
	public final InMemoryPlanRunRepository runRepository;
	public final InMemoryExecutionRecordRepository recordRepository;
	public final InMemoryExecutionWorkspaceRepository workspaceRepository;
	public final PlanApprovalService approvals;
	public final PlanScheduler scheduler;
	public final JobWorker worker;
	public final JobService jobService;
	public final ExecutionEngine engine;
	public final TaskCenterService tasks;
	public final ChangeService changes;
	public final ExecutionWorkspaceService executionWorkspaces;
	public final ExecutionWorkspacePromotionService promotion;
	public final ExecutionCompletionHandoffService handoff;
	public final PlannerService planners;
	public final com.aidevos.orchestrator.memory.MemoryService memoryService;
	public final com.aidevos.orchestrator.testagent.TestAgentService testAgentService;

	/**
	 * @param tempDir          test temp root（execution workspace root 派生）
	 * @param workspaceService source workspace service（promotion/executionWorkspaces 用，必须真实解析 source）
	 * @param worktreeService  worktree-resolving workspace service（ChangeService/commit 用）
	 * @param codexExecutor    codex executor（READ_ONLY / 非 proposal 步骤用；proposal 走 structured）
	 * @param provider         fake AiProviderClient，返回固定合法 CodeChangeProposal JSON
	 * @param runner           test command runner（fake）
	 * @param browserExecutor  browser test executor（fake）
	 * @param plannerModelId   planner mock 返回的 model id（透传 PlanningResult）
	 */
	public CanonicalPipelineFixture(Path tempDir, WorkspaceService workspaceService,
			WorkspaceService worktreeService, CodexExecutor codexExecutor, AiProviderClient provider,
			com.aidevos.orchestrator.testagent.TestCommandRunner runner,
			com.aidevos.orchestrator.testagent.browser.BrowserTestExecutor browserExecutor,
			String plannerModelId) {
		this.auditRepository = new InMemoryAuditRepository();
		this.audit = new AuditService(auditRepository);

		CommandExecutor commands = new CommandExecutor();

		AgentManager agents = new AgentManager();
		agents.register(agent("coder", "codex", true));
		agents.register(agent("analyst", "codex", true));

		ModelResolver modelResolver = mock(ModelResolver.class);
		when(modelResolver.resolve(any(), any())).thenReturn(new com.aidevos.orchestrator.modelregistry.ResolvedModel(
			"AUTO", "deepseek-v4-flash", "deepseek", "codex",
			"https://api.deepseek.com", "PATH"));
		StructuredGenerationExecutor structured = new StructuredGenerationExecutor(modelResolver,
			provider, schemaProvider(), new ObjectMapper());
		ExecutorRegistry executors = new ExecutorRegistry(java.util.List.of(
			new MockAgentExecutor(), codexExecutor, structured));
		ExecutorManager executorManager = new ExecutorManager(agents, executors);

		this.recordRepository = new InMemoryExecutionRecordRepository();
		ExecutionRecordManager records = new ExecutionRecordManager(recordRepository, audit);

		CodingWorkspaceProperties workspaceProperties = new CodingWorkspaceProperties();
		workspaceProperties.setExecutionWorkspaceRoot(
			tempDir.resolve("execution-workspaces").toString());
		this.workspaceRepository = new InMemoryExecutionWorkspaceRepository();
		this.executionWorkspaces = new ExecutionWorkspaceService(workspaceRepository,
			workspaceService, commands, workspaceProperties, audit);
		this.engine = new ExecutionEngine(
			new AgentResolver(agents, new AgentSelector(agents), executorManager, audit),
			records, audit, new InMemoryExecutionAttemptRepository(),
			new DeterministicOperationExecutor(commands), executionWorkspaces);
		this.engine.setToolExecutionService(new com.aidevos.orchestrator.execution.tool.ToolExecutionService(
			commands, new com.aidevos.orchestrator.execution.FailureClassifier()));

		JobStore jobs = new JobStore();
		this.worker = new JobWorker(engine, records, jobs, audit, 8);
		this.jobService = new JobService(jobs, worker, audit);
		worker.start();

		PlannerService planners = mock(PlannerService.class);
		this.planners = planners;
		this.memoryService = new com.aidevos.orchestrator.memory.MemoryService(
			new com.aidevos.orchestrator.memory.InMemoryMemoryRepository());
		PlanSnapshotFactory snapshotFactory = new PlanSnapshotFactory(agents,
			new com.aidevos.orchestrator.tool.ToolRegistry(java.util.List.of()), executors);
		when(planners.createPlan(any(PlanningRequest.class))).thenAnswer(invocation -> {
			PlanningRequest request = invocation.getArgument(0);
			java.util.Map<String, Object> meta = request.metadata() == null
				? java.util.Map.of() : request.metadata();
			PlanSnapshot snapshot = snapshotFactory.capture("v1", meta);
			return PlanningResult.success("hermes", null, codingPlan(request, snapshot));
		});
		PlanValidator validator = new PlanValidator();
		this.approvals = new PlanApprovalService(new PlanApprovalStore(), validator,
			new ObjectMapper(), audit);
		this.runRepository = new InMemoryPlanRunRepository();
		ReplanRequestService replans = new ReplanRequestService(new ReplanRequestStore(),
			new FailureClassifier());
		this.scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvals,
			replans, runRepository, audit);
		this.scheduler.setExecutionStateRepository(new InMemoryExecutionStateRepository());
		this.scheduler.setExecutionWorkspaceService(executionWorkspaces);
		this.scheduler.setExecutionEngine(this.engine);

		this.changes = new ChangeService(new InMemoryChangeRepository(),
			worktreeService == null ? workspaceService : worktreeService, audit);
		this.promotion = new ExecutionWorkspacePromotionService(workspaceRepository,
			workspaceService, commands, audit, records);
		this.taskRepository = new InMemoryTaskRepository();
		this.tasks = new TaskCenterService(planners, approvals, runRepository, audit,
			taskRepository, scheduler);
		this.handoff = new ExecutionCompletionHandoffService(changes, promotion, tasks, audit);
		this.tasks.setCompletionHandoff(handoff);
		this.testAgentService = new com.aidevos.orchestrator.testagent.TestAgentService(runner,
			browserExecutor, tasks, audit, memoryService);
	}

	private static com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider schemaProvider() {
		com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider schema =
			mock(com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider.class);
		when(schema.proposalSchemaText()).thenReturn("{\"summary\":\"\",\"changes\":[]}");
		return schema;
	}

	/**
	 * PHASE-1A 默认 coding plan：AI proposal 步骤（structured generation）+
	 * 确定性 patch.apply 步骤；patch 步骤 requiresWorkspaceChange=true 使 Task
	 * 进入 delivery-bound（ChangeSet 由 completionHandoff 生成）。
	 */
	private static Plan codingPlan(PlanningRequest request, PlanSnapshot snapshot) {
		AgentAssignment coder = new AgentAssignment("coder",
			java.util.List.of("coding", "git"), java.util.List.of());
		PlanStep proposalStep = new PlanStep("step-1", "Produce code change proposal",
			request.goal(), StepStatus.PLANNED, coder,
			java.util.Map.of("sandbox", "read-only", "outputSchema", "code-change-proposal"),
			java.util.List.of(), null, null, java.util.Map.of(),
			java.util.List.of(new ExpectedArtifact("code-change-proposal",
				"code-change-proposal.json", "application/json", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.AI_STEP);
		PlanStep patchStep = new PlanStep("step-2", "Apply code change proposal",
			"Deterministically apply the CodeChangeProposal produced by the AI step",
			StepStatus.PLANNED, coder, java.util.Map.of(),
			java.util.List.of(new ArtifactReference("step-1", "code-change-proposal",
				"code-change-proposal.json", "proposal", true)),
			"deterministic", "patch", java.util.Map.of("command", "apply"),
			coderExpectedArtifacts(), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN,
			false, null, true, StepExecutionType.TOOL_STEP);
		return new Plan("plan-" + request.requestId(), 1, request.goal(), PlanStatus.DRAFT,
			java.util.List.of(proposalStep, patchStep),
			java.util.List.of(new Dependency("step-1", "step-2", true)),
			snapshot, java.time.Instant.now());
	}

	private static java.util.List<ExpectedArtifact> coderExpectedArtifacts() {
		return java.util.List.of(
			new ExpectedArtifact("git-diff", "changes.patch", "text/plain", false, 1),
			new ExpectedArtifact("git-status-after", "git-status-after.txt", "text/plain", false, 1),
			new ExpectedArtifact("codex-result", "codex-result.txt", "text/plain", true, 1));
	}

	private static AgentDefinition agent(String name, String executor, boolean enabled) {
		AgentDefinition definition = new AgentDefinition();
		definition.setName(name);
		definition.setExecutor(executor);
		definition.setEnabled(enabled);
		definition.setCapabilities(name.equals("coder")
			? java.util.List.of("coding", "git")
			: java.util.List.of("analysis", "read-only"));
		return definition;
	}

	/** 轮询等待 Task 到达终态（SUCCESS/FAILED/COMPLETED）。 */
	public TaskRecord awaitTerminal(String taskId) throws InterruptedException {
		for (int i = 0; i < 400; i++) {
			scheduler.reconcile(); // 推进 PlanRun（monitor 在手动装配下不启动）
			TaskRecord task = tasks.getTask(taskId).orElse(null);
			if (task == null) {
				throw new AssertionError("Task not found: " + taskId);
			}
			if (task.getStatus() == TaskStatus.SUCCESS
					|| task.getStatus() == TaskStatus.COMPLETED
					|| task.getStatus() == TaskStatus.FAILED
					|| task.getStatus() == TaskStatus.CANCELLED) {
				return task;
			}
			Thread.sleep(25);
		}
		throw new AssertionError("Task did not reach terminal state: " + taskId);
	}

	/** 轮询等待 Task 的 ChangeSet 生成（READ_WRITE delivery-bound 由 handoff 生成）。 */
	public TaskRecord awaitChangeSet(String taskId) throws InterruptedException {
		for (int i = 0; i < 400; i++) {
			scheduler.reconcile(); // 推进 PlanRun（monitor 在手动装配下不启动）
			tasks.getTask(taskId); // 触发 refresh → completionHandoff.project
			if (!changes.getChangesByTask(taskId).isEmpty()) {
				return tasks.getTask(taskId).orElseThrow();
			}
			TaskRecord task = tasks.getTask(taskId).orElse(null);
			if (task != null && (task.getStatus() == TaskStatus.FAILED
					|| task.getStatus() == TaskStatus.CANCELLED)) {
				com.aidevos.orchestrator.plan.run.PlanRun run = runRepository.get(
					task.getPlanRunId() == null ? "" : task.getPlanRunId());
				throw new AssertionError("Task failed before ChangeSet: " + taskId
					+ " taskError=" + task.getErrorMessage()
					+ " runError=" + (run == null ? null : run.getError()));
			}
			Thread.sleep(25);
		}
		TaskRecord task = tasks.getTask(taskId).orElse(null);
		com.aidevos.orchestrator.plan.run.PlanRun run = task == null || task.getPlanRunId() == null
			? null : runRepository.get(task.getPlanRunId());
		StringBuilder detail = new StringBuilder();
		if (run != null) {
			detail.append(" runStatus=").append(run.getStatus()).append(" runError=").append(run.getError());
			for (com.aidevos.orchestrator.plan.run.StepRun step : run.getSteps()) {
				detail.append(" step[").append(step.getStepId()).append("]=").append(step.getStatus());
			}
		}
		com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace workspace =
			executionWorkspaces.findByTaskId(taskId);
		if (workspace != null) {
			detail.append(" workspace=").append(workspace.getStatus());
			try {
				com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceReview review =
					promotion.review(taskId);
				detail.append(" reviewComplete=").append(review.isComplete())
					.append(" files=").append(review.getChangedFiles())
					.append(" reasons=").append(review.getIncompleteReasons());
			}
			catch (RuntimeException ex) {
				detail.append(" reviewError=").append(ex.getMessage());
			}
		}
		throw new AssertionError("ChangeSet was not created for task: " + taskId + detail);
	}

	@Override
	public void close() {
		worker.stop();
	}

	/** 将执行 workspace 注册为可解析的工作区（canonical ChangeSet.workspaceId 语义）。 */
	public String registerExecutionWorkspace(
			com.aidevos.orchestrator.workspace.WorkspaceRepository targetRepo, String taskId) {
		com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace ws =
			executionWorkspaces.findByTaskId(taskId);
		if (ws == null) {
			throw new IllegalStateException("No execution workspace for task: " + taskId);
		}
		com.aidevos.orchestrator.workspace.Workspace registered =
			new com.aidevos.orchestrator.workspace.Workspace(ws.getId(), ws.getProjectId(),
				ws.getExecutionWorkspace(), ws.getExecutionBranch(),
				com.aidevos.orchestrator.workspace.WorkspaceStatus.READY,
				java.time.Instant.now(), java.time.Instant.now());
		targetRepo.save(registered);
		return ws.getId();
	}
}

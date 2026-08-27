package com.aidevos.orchestrator.plan.schedule;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.aidevos.orchestrator.execution.ExecutionEngine;
import com.aidevos.orchestrator.execution.ExecutionRecordManager;
import com.aidevos.orchestrator.execution.InMemoryExecutionAttemptRepository;
import com.aidevos.orchestrator.agent.AgentResolver;
import com.aidevos.orchestrator.execution.ExecutionRecordRepository;
import com.aidevos.orchestrator.execution.InMemoryExecutionRecordRepository;
import com.aidevos.orchestrator.execution.FailureClass;
import com.aidevos.orchestrator.execution.RunExecutionState;
import com.aidevos.orchestrator.execution.ExecutionArtifact;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.execution.system.RunBookkeepingExecutor;
import com.aidevos.orchestrator.execution.system.SystemStepService;
import com.aidevos.orchestrator.execution.tool.DeterministicTool;
import com.aidevos.orchestrator.execution.tool.ToolExecutionResult;
import com.aidevos.orchestrator.execution.tool.ToolExecutionRequest;
import com.aidevos.orchestrator.execution.tool.ToolExecutionService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceStatus;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import com.aidevos.orchestrator.approval.ApprovalStatus;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.human.HumanApproval;
import com.aidevos.orchestrator.human.HumanApprovalRepository;
import com.aidevos.orchestrator.human.HumanApprovalStatus;
import com.aidevos.orchestrator.human.InMemoryHumanApprovalRepository;
import com.aidevos.orchestrator.job.ExecutionJob;
import com.aidevos.orchestrator.job.JobService;
import com.aidevos.orchestrator.job.JobStatus;
import com.aidevos.orchestrator.job.JobSubmissionResponse;
import com.aidevos.orchestrator.model.ExecutionRecord;
import com.aidevos.orchestrator.model.TaskDefinition;
import com.aidevos.orchestrator.plan.AgentAssignment;
import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.ExpectedArtifact;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStatus;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.RetryPolicy;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.plan.StepStatus;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.StepRun;
import com.aidevos.orchestrator.plan.run.PlanRunStatus;
import com.aidevos.orchestrator.plan.run.InMemoryPlanRunRepository;
import com.aidevos.orchestrator.plan.run.StepRunStatus;
import com.aidevos.orchestrator.planner.replan.ReplanRequestService;
import com.aidevos.orchestrator.planner.replan.ReplanRequest;
import com.aidevos.orchestrator.planner.replan.ReplanRequestStore;
import com.aidevos.orchestrator.planner.replan.FailureClassifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanSchedulerTest {

	private static final Instant NOW = Instant.parse("2026-08-02T06:00:00Z");

	private final Map<String, ExecutionJob> jobs = new LinkedHashMap<>();
	private final List<TaskDefinition> submissions = new ArrayList<>();
	private final List<String> submittedJobIds = new ArrayList<>();
	private JobService jobService;
	private PlanApprovalService approvalService;
	private ReplanRequestService replanRequestService;
	private ReplanRequestStore replanRequestStore;
	private PlanScheduler scheduler;
	private PlanApprovalRequest currentApproval;

	@BeforeEach
	void setUp() {
		jobService = mock(JobService.class);
		approvalService = mock(PlanApprovalService.class);
		replanRequestStore = new ReplanRequestStore();
		replanRequestService = new ReplanRequestService(replanRequestStore,
			new FailureClassifier(), Clock.fixed(NOW, ZoneOffset.UTC));
		when(jobService.submit(any(), any())).thenAnswer(invocation ->
			submit(invocation.getArgument(0), invocation.getArgument(1)));
		when(jobService.get(any())).thenAnswer(invocation -> jobs.get(invocation.getArgument(0)));
		when(approvalService.consume(any())).thenAnswer(invocation -> {
			currentApproval.consume();
			return currentApproval;
		});
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService,
			Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private ExecutionEngine wiredEngine;

	/** PHASE-1A-CLOSURE：把工具服务接进真实 ExecutionEngine（记录唯一写入者），
	 * 再挂到 scheduler。 */
	private void wireTool(ToolExecutionService toolService) {
		wireTool(toolService, new InMemoryExecutionRecordRepository());
	}

	private void wireTool(ToolExecutionService toolService,
			InMemoryExecutionRecordRepository records) {
		wiredEngine = new ExecutionEngine(mock(AgentResolver.class),
			new ExecutionRecordManager(records, AuditService.noop()), AuditService.noop(),
			new InMemoryExecutionAttemptRepository(), null, null);
		wiredEngine.setToolExecutionService(toolService);
		scheduler.setExecutionEngine(wiredEngine);
	}

	@Test
	void shouldExecuteSingleStepPlan() {
		Plan plan = plan(List.of(step("one", true)), List.of());
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		succeed(jobs.values().iterator().next(), true);
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
		assertEquals(1, submissions.size());
	}

	@Test
	void shouldExecuteDependencyStepsSequentially() {
		Plan plan = plan(List.of(step("first", false), step("second", false)),
			List.of(new Dependency("first", "second", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		assertEquals(List.of("first"), submittedStepIds());
		succeed(job(0), false);
		scheduler.reconcile();
		assertEquals(List.of("first", "second"), submittedStepIds());
		succeed(job(1), false);
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(List.of(StepRunStatus.SUCCESS, StepRunStatus.SUCCESS),
			run.getSteps().stream().map(step -> step.getStatus()).toList());
	}

	@Test
	void startLeaseRejectsConcurrentMonitorReconcile() throws Exception {
		InMemoryPlanRunRepository runs = new InMemoryPlanRunRepository();
		CountDownLatch submitted = new CountDownLatch(1);
		CountDownLatch releaseSubmit = new CountDownLatch(1);
		org.mockito.Mockito.doAnswer(invocation -> {
			JobSubmissionResponse response = submit(invocation.getArgument(0),
				invocation.getArgument(1));
			submitted.countDown();
			assertTrue(releaseSubmit.await(5, TimeUnit.SECONDS));
			return response;
		}).when(jobService).submit(any(TaskDefinition.class), any(String.class));
		PlanScheduler concurrent = new PlanScheduler(jobService, new StepTaskFactory(),
			approvalService, replanRequestService, runs, Clock.fixed(NOW, ZoneOffset.UTC));
		approve(plan(List.of(step("one", false)), List.of()));
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var starting = executor.submit(() -> concurrent.start("approval-1"));
			assertTrue(submitted.await(5, TimeUnit.SECONDS));
			concurrent.reconcile();
			releaseSubmit.countDown();
			PlanRun run = starting.get(5, TimeUnit.SECONDS);
			assertEquals(PlanRunStatus.RUNNING, run.getStatus());
			assertEquals(StepRunStatus.RUNNING, run.getSteps().getFirst().getStatus());
			assertEquals(1, run.getSteps().getFirst().getAttempts().size());
			assertEquals(1, submissions.size());
		}
	}

	@Test
	void repeatedReconcileKeepsRunningStepAndSingleAttemptAndJob() {
		approve(plan(List.of(step("one", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");

		scheduler.reconcile();
		scheduler.reconcile();

		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().getFirst().getStatus());
		assertEquals(1, run.getSteps().getFirst().getAttempts().size());
		assertEquals(1, submissions.size());
	}

	@Test
	void successfulAiJobAdvancesPatchAndCompileExactlyOnce() {
		ToolExecutionService tools = mock(ToolExecutionService.class);
		List<DeterministicTool> calls = new ArrayList<>();
		when(tools.execute(any())).thenAnswer(invocation -> {
			ToolExecutionRequest request = invocation.getArgument(0);
			calls.add(request.tool());
			String output = request.tool() == DeterministicTool.PATCH
				? "diff --git a/Hello.java b/Hello.java" : "BUILD SUCCESS";
			return new ToolExecutionResult(request.tool(), true, 0, output, null, 5, null);
		});
		ExecutionWorkspaceService workspace = mock(ExecutionWorkspaceService.class);
		when(workspace.findByTaskId("request-1")).thenReturn(new ExecutionWorkspace(
			"ws-1", "request-1", "proj-1", "w-1",
			"/home/administrator/workspace/ai-dev-os",
			"/tmp/ai-dev-os-worktrees/task-request-1", "git-worktree",
			ExecutionWorkspaceStatus.READY, "base-rev", NOW, NOW));
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, new InMemoryPlanRunRepository(),
			Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(tools);
		scheduler.setExecutionWorkspaceService(workspace);

		PlanStep ai = new PlanStep("ai", "Generate", "Generate proposal", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), Map.of(), List.of(),
			null, null, Map.of(), List.of(new ExpectedArtifact("code-change-proposal",
				"code-change-proposal.json", "application/json", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.AI_STEP);
		PlanStep patch = new PlanStep("patch", "Apply", "Apply proposal", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), Map.of(),
			List.of(new ArtifactReference("ai", "code-change-proposal",
				"code-change-proposal.json", "proposal", true)), "deterministic", "patch",
			Map.of("command", "apply"), List.of(new ExpectedArtifact("git-diff",
				"changes.patch", "text/plain", true, 1)), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, null, true, StepExecutionType.TOOL_STEP);
		PlanStep compile = new PlanStep("compile", "Compile", "Compile", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), Map.of(), List.of(),
			"deterministic", "maven", Map.of("command", "compile"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		Plan plan = planWithMetadata(List.of(ai, patch, compile),
			List.of(new Dependency("ai", "patch", true),
				new Dependency("patch", "compile", true)),
			Map.of("executionMode", "READ_WRITE"));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		ExecutionResult generated = result(true, false);
		ExecutionArtifact proposal = new ExecutionArtifact();
		proposal.setType("code-change-proposal");
		proposal.setName("code-change-proposal.json");
		proposal.setMediaType("application/json");
		proposal.setContent("{\"changes\":[]}");
		generated.setArtifacts(List.of(proposal));
		job(0).markSucceeded(generated, "record-ai");

		scheduler.reconcile();
		scheduler.reconcile();
		scheduler.reconcile();
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus(), run.getError());
		assertEquals(List.of(DeterministicTool.PATCH, DeterministicTool.MAVEN), calls);
		assertTrue(run.getSteps().stream().allMatch(step -> step.getAttempts().size() == 1));
		assertEquals("record-ai",
			run.getSteps().getFirst().getCurrentAttempt().getExecutionRecordId());
	}

	@Test
	void shouldPassOnlyExplicitlyReferencedArtifactsToDependentStep() {
		PlanStep source = new PlanStep("source", "Source", "Produce evidence",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of(), List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("text", "result", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		PlanStep consumer = new PlanStep("consumer", "Consumer", "Use evidence",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of("mode", "focused"),
			List.of(new ArtifactReference("source", "text", "result", "evidence", true)),
			null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false);
		Plan plan = plan(List.of(source, consumer),
			List.of(new Dependency("source", "consumer", true)));
		approve(plan);

		scheduler.start("approval-1");
		ExecutionResult sourceResult = result(true, true);
		sourceResult.getArtifacts().getFirst().setContent("explicit evidence");
		job(0).markSucceeded(sourceResult, "record-source");
		scheduler.reconcile();

		Map<?, ?> inputs = (Map<?, ?>) submissions.get(1).getParameters().get("inputs");
		Map<?, ?> evidence = (Map<?, ?>) inputs.get("evidence");
		assertEquals("explicit evidence", evidence.get("content"));
		assertEquals("record-source", evidence.get("executionRecordId"));
		assertEquals("focused", submissions.get(1).getParameters().get("mode"));
		assertEquals("request-1", submissions.get(1).getParameters().get("originalTaskId"));
		assertEquals("", submissions.get(1).getParameters().get("projectId"));
		assertEquals("", submissions.get(1).getParameters().get("workspaceId"));
		assertEquals("", submissions.get(1).getParameters().get("workspacePath"));
		assertEquals("", submissions.get(1).getParameters().get("executionMode"));
		assertEquals(Set.of("mode", "inputs", "originalTaskId", "projectId", "workspaceId",
			"workspacePath", "executionMode"), submissions.get(1).getParameters().keySet());
	}

	@Test
	void jobL3FailureStopsPlanAndLeavesLaterStepPending() {
		Plan plan = plan(List.of(step("first", false), step("second", false)),
			List.of(new Dependency("first", "second", true)));
		approve(plan);
		PlanRun run = scheduler.start("approval-1");

		ExecutionResult failure = result(false, false);
		job(0).markFailed(failure, "credential invalid", "record-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.PENDING, run.getSteps().get(1).getStatus());
		assertEquals(1, submissions.size());
		assertEquals("FIX_CREDENTIAL",
			scheduler.executionState(run.getId()).getRecommendedAction());
	}

	@Test
	void invalidAiFinalAnswerNeedsInterventionAndDoesNotAdvancePlan() {
		Plan plan = plan(List.of(step("analysis", false), step("bookkeeping", false)),
			List.of(new Dependency("analysis", "bookkeeping", true)));
		approve(plan);
		PlanRun run = scheduler.start("approval-1");

		ExecutionResult failure = result(false, false);
		failure.setMessage("AI final answer required: model output did not satisfy the Analysis Schema");
		failure.getMetadata().put("errorCode", "AI_FINAL_ANSWER_REQUIRED");
		job(0).markFailed(failure, failure.getMessage(), "record-analysis");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertEquals(StepRunStatus.PENDING, run.getSteps().get(1).getStatus());
		assertEquals(1, submissions.size(), "bookkeeping and implicit AI retry must not be submitted");
	}

	@Test
	void missingExpectedArtifactShouldFailStep() {
		Plan plan = plan(List.of(step("one", true)), List.of());
		approve(plan);
		PlanRun run = scheduler.start("approval-1");

		succeed(job(0), false);
		scheduler.reconcile();

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals("Expected artifact requirements were not satisfied", run.getError());
	}

	@Test
	void codexGitDiffShouldSatisfyCoderArtifactContract() {
		PlanStep coder = new PlanStep("code", "Implement", "Write code", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		approve(plan(List.of(coder), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult result = new ExecutionResult();
		result.setSuccess(true);
		ExecutionArtifact patch = new ExecutionArtifact();
		patch.setType("git-diff");
		patch.setName("changes.patch");
		patch.setMediaType("text/plain");
		result.setArtifacts(List.of(patch));
		job(0).markSucceeded(result, "record-codex");

		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
	}

	@Test
	void requiredWorkspaceChangeRejectsEmptyPatchEvenWhenArtifactExists() {
		PlanStep coder = new PlanStep("code", "Implement", "Write code", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, true);
		approve(plan(List.of(coder), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult result = new ExecutionResult();
		result.setSuccess(true);
		ExecutionArtifact patch = new ExecutionArtifact();
		patch.setType("git-diff"); patch.setName("changes.patch"); patch.setMediaType("text/plain");
		patch.setContent(""); result.setArtifacts(List.of(patch));
		job(0).markSucceeded(result, "record-empty");

		scheduler.reconcile();

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals("EXPECTED_WORKSPACE_CHANGE_NOT_FOUND: required workspace change was not produced",
			run.getError());
	}

	@Test
	void requiredWorkspaceChangeAcceptsTrackedPatch() {
		PlanStep coder = new PlanStep("code", "Implement", "Write code", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, true);
		approve(plan(List.of(coder), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult result = new ExecutionResult(); result.setSuccess(true);
		ExecutionArtifact patch = new ExecutionArtifact(); patch.setType("git-diff");
		patch.setName("changes.patch"); patch.setMediaType("text/plain"); patch.setContent("diff --git a/A b/A\n");
		result.setArtifacts(List.of(patch)); job(0).markSucceeded(result, "record-patch");

		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
	}

	@Test
	void requiredWorkspaceChangeAcceptsUntrackedFileOnly() {
		PlanStep coder = new PlanStep("code", "Implement", "Write code", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, true);
		approve(plan(List.of(coder), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult result = new ExecutionResult(); result.setSuccess(true);
		ExecutionArtifact untracked = new ExecutionArtifact(); untracked.setType("git-untracked-files");
		untracked.setName("untracked-files.txt"); untracked.getMetadata().put("count", 1);
		result.setArtifacts(List.of(untracked)); job(0).markSucceeded(result, "record-untracked");

		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
	}

	@Test
	void shouldMapAgentCapabilitiesParametersAndCorrelationMetadata() {
		PlanStep toolStep = new PlanStep("tool-step", "Read", "Read file", StepStatus.PLANNED,
			new AgentAssignment("tool-agent", List.of("tool", "read-only"), List.of()),
			"filesystem", "read_text_file", Map.of("path", "README.md"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		Plan plan = plan(List.of(toolStep), List.of());
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		TaskDefinition task = submissions.getFirst();

		assertEquals("tool-agent", task.getAgentName());
		assertEquals(List.of("tool", "read-only"), task.getRequiredCapabilities());
		assertEquals("filesystem", ((Map<?, ?>) task.getParameters().get("tool")).get("provider"));
		assertEquals(run.getId(), task.getMetadata().get("planRunId"));
		assertEquals(run.getSteps().getFirst().getId(), task.getMetadata().get("stepRunId"));
		assertEquals(run.getSteps().getFirst().getCurrentAttempt().getId(),
			task.getMetadata().get("attemptId"));
	}

	@Test
	void approvedPlanCanExecute() {
		Plan plan = plan(List.of(step("one", false)), List.of());
		approve(plan);

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
		assertEquals(ApprovalStatus.CONSUMED, currentApproval.getStatus());
		assertEquals("approval-1", run.getApprovalId());
		assertEquals(1, submissions.size());
	}

	@Test
	void sameApprovalCannotStartASecondPlanRun() {
		approve(plan(List.of(step("one", false)), List.of()));

		PlanRun first = scheduler.start("approval-1");

		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));
		assertEquals(1, scheduler.getAll().size());
		assertEquals(first.getId(), scheduler.getAll().getFirst().getId());
		assertEquals(1, submissions.size());
	}

	@Test
	void unapprovedPlanMustBeRejected() {
		PlanApprovalRequest pending = approval(plan(List.of(step("one", false)), List.of()));
		currentApproval = pending;
		when(approvalService.get("approval-1")).thenReturn(pending);

		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));
		assertEquals(0, submissions.size());
		verify(approvalService, never()).consume("approval-1");
	}

	@Test
	void rejectedPlanMustBeRejected() {
		PlanApprovalRequest rejected = approval(plan(List.of(step("one", false)), List.of()));
		rejected.reject("reviewer", "unsafe", NOW);
		currentApproval = rejected;
		when(approvalService.get("approval-1")).thenReturn(rejected);

		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));
		assertEquals(0, submissions.size());
		verify(approvalService, never()).consume("approval-1");
	}

	@Test
	void consumedPlanMustBeRejected() {
		approve(plan(List.of(step("one", false)), List.of()));
		currentApproval.consume();

		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));
		assertEquals(0, submissions.size());
	}

	@Test
	void planRunCreationFailureMustLeaveApprovalApproved() {
		PlanApprovalRequest broken = mock(PlanApprovalRequest.class);
		when(broken.getStatus()).thenReturn(ApprovalStatus.APPROVED);
		when(broken.getPlan()).thenThrow(new IllegalStateException("plan unavailable"));
		when(approvalService.get("approval-1")).thenReturn(broken);

		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));

		assertEquals(ApprovalStatus.APPROVED, broken.getStatus());
		assertEquals(0, scheduler.getAll().size());
		verify(approvalService, never()).consume("approval-1");
	}

	@Test
	void firstJobSubmissionFailureMustLeaveConsumedApprovalAndFailedRun() {
		approve(plan(List.of(step("one", false)), List.of()));
		doThrow(new IllegalStateException("queue unavailable")).when(jobService)
			.submit(any(), any());

		PlanRun run = scheduler.start("approval-1");

		assertEquals(ApprovalStatus.CONSUMED, currentApproval.getStatus());
		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals("queue unavailable", run.getError());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertEquals(run.getId(), scheduler.getAll().getFirst().getId());
		assertThrows(IllegalStateException.class, () -> scheduler.start("approval-1"));
	}

	@Test
	void failedStepShouldCreateReplanRequestWithoutExecutingNewPlan() {
		Plan plan = plan(List.of(step("completed", false), replanStep("failed")),
			List.of(new Dependency("completed", "failed", true)));
		approve(plan);
		PlanRun run = scheduler.start("approval-1");
		succeed(job(0), false);
		scheduler.reconcile();
		ExecutionResult failure = result(false, true);
		failure.setMessage("tool failed");
		failure.getMetadata().put("toolResultCode", "MCP_ERROR");
		job(1).markFailed(failure, "tool failed", "record-2");

		scheduler.reconcile();

		ReplanRequest request = replanRequestStore.findByPlanRun(run.getId());
		assertEquals(PlanRunStatus.REPLAN_REQUIRED, run.getStatus());
		assertEquals("failed", request.failedStepId());
		assertEquals(List.of("completed"), request.completedSteps());
		assertEquals("record-2", request.executionRecord().id());
		assertEquals(1, request.artifactReferences().size());
		assertEquals("TOOL_ERROR", request.failureClassification().name());
		assertEquals(2, submissions.size());
	}

	@Test
	void toolStepRunsDeterministicallyWithoutJob() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService, records);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, true, 0, "On branch main", null, 5, null));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
		assertEquals(0, submissions.size());
		verify(toolService, times(1)).execute(any());
		ExecutionRecord record = records.getAll().getFirst();
		assertEquals("deterministic", record.getExecutorName());
		assertEquals("TOOL_STEP", record.getExecutionType());
		assertEquals("FAST", record.getValidationProfile());
		assertEquals("SUCCESS", record.getStatus());
	}

	@Test
	void systemStepExecutesViaSystemServiceWithoutAiOrToolCalls() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService);
		scheduler.setSystemStepService(
			new SystemStepService(List.of(new RunBookkeepingExecutor(mock(AuditService.class)))));
		PlanStep systemStep = new PlanStep("system", "Record run bookkeeping",
			"Persist a deterministic bookkeeping record", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("action", "run-bookkeeping"), List.of(), null, null, Map.of(), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.SYSTEM_STEP);
		approve(plan(List.of(systemStep), List.of()));

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
		assertEquals(0, submissions.size());
		verify(jobService, never()).submit(any(), any());
		verify(toolService, never()).execute(any());
		// PHASE-1A：SYSTEM_STEP 不再写业务 ExecutionRecord（唯一写者是 ExecutionEngine）
		assertEquals(0, records.getAll().size());
	}

	@Test
	void illegalSystemStepFailsClosed() {
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		scheduler.setSystemStepService(
			new SystemStepService(List.of(new RunBookkeepingExecutor(mock(AuditService.class)))));
		PlanStep systemStep = new PlanStep("system", "Record run bookkeeping",
			"Persist a deterministic bookkeeping record", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("action", "unknown-action"), List.of(), null, null, Map.of(), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.SYSTEM_STEP);
		approve(plan(List.of(systemStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertTrue(run.getError().contains("Unsupported system action: unknown-action"));
		assertEquals(0, submissions.size());
		verify(jobService, never()).submit(any(), any());
		assertTrue(records.getAll().isEmpty());
	}

	@Test
	void toolStepL1FailureIsNotRetriedAtToolLayer() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "fatal: something failed", 3,
			FailureClass.EXECUTOR_FAILED));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertTrue(run.getError().contains("Tool step failed"));
		verify(toolService, times(1)).execute(any());
		assertEquals(0, submissions.size());
	}

	@Test
	void toolStepL3CredentialFailureDoesNotRetryOrInvokeAi() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "authentication failed", 3,
			FailureClass.CREDENTIAL_MISSING));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		verify(toolService, times(1)).execute(any());
		verify(jobService, never()).submit(any(), any());
		assertEquals("HUMAN_REQUIRED",
			scheduler.executionState(run.getId()).getInterventionStatus());
	}

	@Test
	void toolStepTransientFailureRetriesUpToBudget() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "connection refused", 3,
			FailureClass.NETWORK_ERROR));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		verify(toolService, times(2)).execute(any());
		assertEquals(0, submissions.size());
		assertEquals("HUMAN_INTERVENTION_REQUIRED",
			scheduler.executionState(run.getId()).getInterventionStatus());
		assertEquals("CHECK_NETWORK",
			scheduler.executionState(run.getId()).getRecommendedAction());
	}

	@Test
	void efficiencySmokeToolStepShellEchoSucceeds() {
		CommandResult commandResult = new CommandResult();
		commandResult.setSuccess(true);
		commandResult.setExitCode(0);
		commandResult.setOutput("EXECUTION_EFFICIENCY_OK");
		CommandExecutor commandExecutor = mock(CommandExecutor.class);
		when(commandExecutor.execute(any(CommandOptions.class))).thenReturn(commandResult);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(new ToolExecutionService(commandExecutor,
			new com.aidevos.orchestrator.execution.FailureClassifier(), mock(HttpClient.class)),
			records);
		PlanStep shellStep = new PlanStep("shell", "Smoke", "Echo marker", StepStatus.PLANNED,
			new AgentAssignment("deterministic", List.of(), List.of()),
			"shell", null, Map.of("command", "echo EXECUTION_EFFICIENCY_OK"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false)
			.withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(shellStep), List.of()));

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(0, submissions.size());
		verify(jobService, never()).submit(any(), any());
		org.mockito.ArgumentCaptor<CommandOptions> commandCaptor =
			org.mockito.ArgumentCaptor.forClass(CommandOptions.class);
		verify(commandExecutor, times(1)).execute(commandCaptor.capture());
		assertEquals(List.of("sh", "-c", "echo EXECUTION_EFFICIENCY_OK"),
			commandCaptor.getValue().getCommand());
		ExecutionRecord record = records.getAll().getFirst();
		assertEquals("deterministic", record.getExecutorName());
		assertEquals("TOOL_STEP", record.getExecutionType());
		assertEquals("FAST", record.getValidationProfile());
		assertEquals("SUCCESS", record.getStatus());
		assertTrue(record.getOutput().contains("EXECUTION_EFFICIENCY_OK"));
	}

	@Test
	void toolStepWithoutExecutorFailsClosed() {
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertTrue(run.getError().contains("Deterministic tool execution service unavailable"));
		assertEquals(0, submissions.size());
	}

	@Test
	void humanGateStepPausesWithoutJobOrToolCall() {
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		approve(plan(List.of(gate), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.WAITING_APPROVAL, run.getStatus());
		assertEquals(StepRunStatus.WAITING_APPROVAL, run.getSteps().getFirst().getStatus());
		assertEquals(0, submissions.size());

		scheduler.reconcile();

		assertEquals(PlanRunStatus.WAITING_APPROVAL, run.getStatus());
		assertEquals(0, submissions.size());
	}

	@Test
	void humanGateApproveResumesAndContinuesNextStep() {
		HumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		Plan plan = plan(List.of(gate, step("after", false)),
			List.of(new Dependency("gate", "after", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.WAITING_APPROVAL, run.getStatus());
		assertEquals(StepRunStatus.WAITING_APPROVAL, run.getSteps().getFirst().getStatus());
		assertEquals(0, submissions.size());
		assertEquals(HumanApprovalStatus.PENDING, approvals.list().getFirst().getStatus());

		scheduler.approveHumanGate(run.getId(), "gate", "reviewer", "approved");
		scheduler.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().get(1).getStatus());
		assertEquals(1, submissions.size());
		assertEquals(PlanRunStatus.RUNNING, run.getStatus());

		succeed(job(0), false);
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(1).getStatus());
	}

	@Test
	void humanGateRejectTerminatesStepAndRun() {
		HumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		Plan plan = plan(List.of(gate, step("after", false)),
			List.of(new Dependency("gate", "after", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.rejectHumanGate(run.getId(), "gate", "reviewer", "not now");
		scheduler.reconcile();

		assertEquals(StepRunStatus.FAILED, run.getSteps().get(0).getStatus());
		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertTrue(run.getError().contains("Human gate rejected by reviewer"));
		assertEquals(0, submissions.size());
	}

	@Test
	void humanGateApproveIsIdempotentAndRejectAfterApproveConflicts() {
		HumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		approve(plan(List.of(gate), List.of()));

		PlanRun run = scheduler.start("approval-1");
		HumanApproval first = scheduler.approveHumanGate(run.getId(), "gate", "reviewer", "ok");
		HumanApproval second = scheduler.approveHumanGate(run.getId(), "gate", "reviewer", "again");

		assertEquals(HumanApprovalStatus.APPROVED, first.getStatus());
		assertEquals(first, second);
		assertEquals(1, approvals.list().size());
		assertThrows(IllegalStateException.class,
			() -> scheduler.rejectHumanGate(run.getId(), "gate", "reviewer", "no"));
	}

	@Test
	void humanGateRejectIsIdempotentAndApproveAfterRejectConflicts() {
		HumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		approve(plan(List.of(gate), List.of()));

		PlanRun run = scheduler.start("approval-1");
		HumanApproval first = scheduler.rejectHumanGate(run.getId(), "gate", "reviewer", "no");
		HumanApproval second = scheduler.rejectHumanGate(run.getId(), "gate", "reviewer", "no again");

		assertEquals(HumanApprovalStatus.REJECTED, first.getStatus());
		assertEquals(first, second);
		assertEquals(1, approvals.list().size());
		assertThrows(IllegalStateException.class,
			() -> scheduler.approveHumanGate(run.getId(), "gate", "reviewer", "yes"));
	}

	@Test
	void humanGateDecisionRequiresPausedGate() {
		HumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep aiStep = step("ai", false);
		approve(plan(List.of(aiStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertThrows(IllegalStateException.class,
			() -> scheduler.approveHumanGate(run.getId(), "ai", "reviewer", "yes"));
		assertThrows(IllegalArgumentException.class,
			() -> scheduler.approveHumanGate("missing-run", "gate", "reviewer", "yes"));
	}

	@Test
	void humanGateApprovedDecisionSurvivesSchedulerRestart() {
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		InMemoryHumanApprovalRepository approvals = new InMemoryHumanApprovalRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		scheduler.setHumanApprovalRepository(approvals);
		PlanStep gate = step("gate", false).withExecutionType(StepExecutionType.HUMAN_GATE);
		Plan plan = plan(List.of(gate, step("after", false)),
			List.of(new Dependency("gate", "after", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		assertEquals(PlanRunStatus.WAITING_APPROVAL, run.getStatus());
		assertEquals(0, submissions.size());
		scheduler.approveHumanGate(run.getId(), "gate", "reviewer", "approved");

		// Simulated restart: a fresh scheduler shares only the persisted
		// repositories (plan runs + human approvals); all scheduler state is new.
		PlanScheduler restarted = new PlanScheduler(jobService, new StepTaskFactory(),
			approvalService, replanRequestService, runRepository,
			Clock.fixed(NOW, ZoneOffset.UTC));
		restarted.setHumanApprovalRepository(approvals);
		restarted.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().get(1).getStatus());
		assertEquals(1, submissions.size());
		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
	}

	@Test
	void taskMetadataCarriesExecutionTypeAndValidationProfile() {
		PlanStep aiStep = step("ai", false);
		approve(plan(List.of(aiStep), List.of()));

		scheduler.start("approval-1");

		TaskDefinition task = submissions.getFirst();
		assertEquals("AI_STEP", task.getMetadata().get("executionType"));
		assertEquals("FAST", task.getMetadata().get("validationProfile"));
		assertEquals(20, task.getMetadata().get("maxAiCalls"));
		assertEquals(1, task.getMetadata().get("maxToolRetries"));
	}

	@Test
	void toolRetryLimitStopsExecutionWithoutInfiniteRetry() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "connection refused", 3,
			FailureClass.NETWORK_ERROR));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxToolAttempts", 1);
		approve(planWithMetadata(List.of(toolStep), List.of(), limits));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertEquals("LIMIT_REACHED", scheduler.executionState(run.getId()).getInterventionStatus());
		verify(toolService, times(2)).execute(any());
		verify(jobService, never()).submit(any(), any());
	}

	@Test
	void aiRepairLimitRoutesToHumanIntervention() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxRepairAttempts", 1);
		approve(planWithMetadata(List.of(step("ai", false)), List.of(), limits));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure: cannot find symbol");
		job(0).markFailed(failure, "build failure: cannot find symbol", "record-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		RunExecutionState state = scheduler.executionState(run.getId());
		assertEquals(1, state.getRepairAttempts());
		assertEquals("HUMAN_INTERVENTION_REQUIRED", state.getInterventionStatus());
		assertEquals("BUILD_FAILED", state.getLastFailureClass());
		assertEquals("L1_AI_RECOVERABLE", state.getLastSeverity());
		assertEquals("RETRY_AI", state.getLastResponse());
	}

	@Test
	void replanLimitStopsInsteadOfReplanning() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxReplanAttempts", 1);
		approve(planWithMetadata(List.of(replanStep("failed")), List.of(), limits));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("tool failed");
		job(0).markFailed(failure, "tool failed", "record-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(null, replanRequestStore.findByPlanRun(run.getId()));
		assertEquals("LIMIT_REACHED",
			scheduler.executionState(run.getId()).getInterventionStatus());
	}

	@Test
	void maxTotalAttemptsBlocksAllExecution() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxTotalAttempts", 0);
		approve(planWithMetadata(List.of(step("ai", false)), List.of(), limits));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(0, submissions.size());
		verify(jobService, never()).submit(any(), any());
	}

	@Test
	void l2FailureRoutesToHumanGate() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "merge conflict", 3,
			FailureClass.GIT_CONFLICT));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals("HUMAN_GATE", scheduler.executionState(run.getId()).getInterventionStatus());
		verify(toolService, times(1)).execute(any());
		verify(jobService, never()).submit(any(), any());
	}

	@Test
	void l4FailureStopsImmediately() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SHELL, false, 1, null, "state corruption detected", 3,
			FailureClass.STATE_CORRUPTION));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals("STOPPED_SYSTEM_FAILURE",
			scheduler.executionState(run.getId()).getInterventionStatus());
		verify(toolService, times(1)).execute(any());
		verify(jobService, never()).submit(any(), any());
	}

	@Test
	void executionCountersSurviveSchedulerRestart() {
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository states =
			new com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		scheduler.setExecutionStateRepository(states);
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "connection refused", 3,
			FailureClass.NETWORK_ERROR));
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxToolAttempts", 1);
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(planWithMetadata(List.of(toolStep), List.of(), limits));

		PlanRun run = scheduler.start("approval-1");
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(1, scheduler.executionState(run.getId()).getToolAttempts());
		assertEquals(1, scheduler.executionState(run.getId()).getTotalAttempts());

		// Simulated restart: a fresh scheduler shares the persisted execution
		// state repository; counters and intervention status must survive.
		PlanScheduler restarted = new PlanScheduler(jobService, new StepTaskFactory(),
			approvalService, replanRequestService, runRepository,
			Clock.fixed(NOW, ZoneOffset.UTC));
		restarted.setExecutionStateRepository(states);
		restarted.setExecutionEngine(wiredEngine);
		restarted.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(1, restarted.executionState(run.getId()).getToolAttempts());
		assertEquals("LIMIT_REACHED",
			restarted.executionState(run.getId()).getInterventionStatus());
		verify(toolService, times(2)).execute(any());
	}

	@Test
	void schedulerDoesNotReconcileInterventionRunsOrGrowAiCalls() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxAiAttempts", 1);
		approve(planWithMetadata(List.of(step("first", false), step("second", false)),
			List.of(new Dependency("first", "second", true)), limits));
		PlanRun run = scheduler.start("approval-1");
		assertEquals(1, submissions.size());
		succeed(job(0), false);
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(1, scheduler.executionState(run.getId()).getAiAttempts());
		assertEquals(1, submissions.size());

		for (int tick = 0; tick < 5; tick++) {
			scheduler.reconcile();
		}
		assertEquals(1, submissions.size());
		assertEquals(1, scheduler.executionState(run.getId()).getAiAttempts());
		verify(jobService, times(1)).submit(any(), any());
	}

	@Test
	void aiJobL1FailureCreatesSingleRepairJob() {
		approve(plan(List.of(step("ai", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure: cannot find symbol");
		job(0).markFailed(failure, "build failure: cannot find symbol", "record-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().getFirst().getStatus());
		assertEquals(2, submissions.size());
		RunExecutionState state = scheduler.executionState(run.getId());
		assertEquals(1, state.getRepairAttempts());
		assertEquals(true, submissions.get(1).getMetadata().get("isRepair"));
		assertEquals(1, submissions.get(1).getMetadata().get("repairAttempt"));
	}

	@Test
	void reconcileDoesNotDuplicateRepairJob() {
		approve(plan(List.of(step("ai", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure");
		job(0).markFailed(failure, "build failure", "record-1");
		scheduler.reconcile();
		assertEquals(2, submissions.size());

		for (int tick = 0; tick < 3; tick++) {
			scheduler.reconcile();
		}

		assertEquals(2, submissions.size());
		verify(jobService, times(2)).submit(any(), any());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().getFirst().getStatus());
	}

	@Test
	void repairJobSuccessContinuesOriginalPlan() {
		Plan plan = plan(List.of(step("first", false), step("second", false)),
			List.of(new Dependency("first", "second", true)));
		approve(plan);
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("test failed");
		job(0).markFailed(failure, "test failed", "record-1");
		scheduler.reconcile();
		assertEquals(2, submissions.size());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().get(0).getStatus());

		succeed(job(1), false);
		scheduler.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().get(1).getStatus());
		assertEquals(3, submissions.size());
		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
	}

	@Test
	void repairFailureReachesBudgetThenNeedsIntervention() {
		approve(plan(List.of(step("ai", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure");
		job(0).markFailed(failure, "build failure", "record-1");
		scheduler.reconcile();
		assertEquals(2, submissions.size());

		job(1).markFailed(failure, "build failure", "record-2");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		RunExecutionState state = scheduler.executionState(run.getId());
		assertEquals(2, state.getRepairAttempts());
		assertEquals("HUMAN_INTERVENTION_REQUIRED", state.getInterventionStatus());
		assertEquals("REVIEW_CODE", state.getRecommendedAction());
		assertEquals(2, submissions.size());
	}

	@Test
	void maxAiAttemptsBlocksRepairJobCreation() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxAiAttempts", 1);
		approve(planWithMetadata(List.of(step("ai", false)), List.of(), limits));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure");
		job(0).markFailed(failure, "build failure", "record-1");
		scheduler.reconcile();

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(1, submissions.size());
		verify(jobService, times(1)).submit(any(), any());
		assertEquals(1, scheduler.executionState(run.getId()).getAiAttempts());
	}

	@Test
	void usageLimitDoesNotAutoRetryOrSwitchModel() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "usage limit exceeded", 3,
			FailureClass.USAGE_LIMIT));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		verify(toolService, times(1)).execute(any());
		verify(jobService, never()).submit(any(), any());
		assertEquals("HUMAN_REQUIRED",
			scheduler.executionState(run.getId()).getInterventionStatus());
		assertEquals("RETRY_MANUALLY",
			scheduler.executionState(run.getId()).getRecommendedAction());
	}

	@Test
	void repairStateSurvivesSchedulerRestart() {
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository states =
			new com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		scheduler.setExecutionStateRepository(states);
		approve(plan(List.of(step("ai", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("build failure");
		job(0).markFailed(failure, "build failure", "record-1");
		scheduler.reconcile();
		assertEquals(2, submissions.size());
		assertEquals(1, scheduler.executionState(run.getId()).getRepairAttempts());

		PlanScheduler restarted = new PlanScheduler(jobService, new StepTaskFactory(),
			approvalService, replanRequestService, runRepository,
			Clock.fixed(NOW, ZoneOffset.UTC));
		restarted.setExecutionStateRepository(states);
		restarted.reconcile();

		assertEquals(1, restarted.executionState(run.getId()).getRepairAttempts());
		assertEquals(2, submissions.size());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().getFirst().getStatus());
	}

	@Test
	void interventionRetryResumesSchedulerAndContinuesPlan() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "authentication failed", 3,
			FailureClass.CREDENTIAL_MISSING)).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, true, 0, "On branch main", null, 5, null));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		Plan plan = plan(List.of(toolStep, step("second", false)),
			List.of(new Dependency("tool", "second", true)));
		approve(plan);
		PlanRun run = scheduler.start("approval-1");
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().get(0).getStatus());

		scheduler.decideIntervention(run.getId(), "RETRY", "credential fixed");

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.RUNNING, run.getSteps().get(1).getStatus());
		assertEquals(PlanRunStatus.RUNNING, run.getStatus());
		assertEquals(1, submissions.size());
		verify(toolService, times(2)).execute(any());
	}

	@Test
	void interventionRetryKeepsAttemptBudgets() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "authentication failed", 3,
			FailureClass.CREDENTIAL_MISSING)).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, true, 0, "ok", null, 5, null));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));
		PlanRun run = scheduler.start("approval-1");
		RunExecutionState before = scheduler.executionState(run.getId());
		assertEquals(1, before.getToolAttempts());
		assertEquals(1, before.getTotalAttempts());
		assertEquals(1, before.getConsecutiveFailures());

		scheduler.decideIntervention(run.getId(), "RETRY", null);

		RunExecutionState after = scheduler.executionState(run.getId());
		assertEquals(2, after.getToolAttempts());
		assertEquals(2, after.getTotalAttempts());
		assertEquals(0, after.getConsecutiveFailures());
		assertEquals("NONE", after.getInterventionStatus());
		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());
	}

	@Test
	void interventionReplanFollowsReplanPath() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "authentication failed", 3,
			FailureClass.CREDENTIAL_MISSING));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));
		PlanRun run = scheduler.start("approval-1");
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());

		scheduler.decideIntervention(run.getId(), "REPLAN", "replan this");

		assertEquals(PlanRunStatus.REPLAN_REQUIRED, run.getStatus());
		assertEquals(1, scheduler.executionState(run.getId()).getReplanAttempts());
		assertEquals("tool", replanRequestStore.findByPlanRun(run.getId()).failedStepId());
	}

	@Test
	void interventionReplanFailsClosedWhenBudgetExhausted() {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("maxReplanAttempts", 1);
		approve(planWithMetadata(List.of(replanStep("failed")), List.of(), limits));
		PlanRun run = scheduler.start("approval-1");
		ExecutionResult failure = result(false, false);
		failure.setMessage("tool failed");
		job(0).markFailed(failure, "tool failed", "record-1");
		scheduler.reconcile();
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());

		assertThrows(IllegalStateException.class,
			() -> scheduler.decideIntervention(run.getId(), "REPLAN", "again"));
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());
	}

	@Test
	void interventionAbortStopsSchedulerAndIsIdempotent() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		wireTool(toolService);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.GIT, false, 1, null, "authentication failed", 3,
			FailureClass.CREDENTIAL_MISSING));
		PlanStep toolStep = step("tool", false).withExecutionType(StepExecutionType.TOOL_STEP);
		approve(plan(List.of(toolStep), List.of()));
		PlanRun run = scheduler.start("approval-1");
		assertEquals(PlanRunStatus.NEEDS_INTERVENTION, run.getStatus());

		scheduler.decideIntervention(run.getId(), "ABORT", "not now");
		assertEquals(PlanRunStatus.ABORTED, run.getStatus());
		scheduler.decideIntervention(run.getId(), "ABORT", "again");
		assertEquals(PlanRunStatus.ABORTED, run.getStatus());

		for (int tick = 0; tick < 3; tick++) {
			scheduler.reconcile();
		}
		verify(toolService, times(1)).execute(any());
		verify(jobService, never()).submit(any(), any());
	}

	@Test
	void interventionOnNonInterventionRunFailsClosed() {
		approve(plan(List.of(step("ai", false)), List.of()));
		PlanRun run = scheduler.start("approval-1");
		succeed(job(0), false);
		scheduler.reconcile();
		assertEquals(PlanRunStatus.SUCCESS, run.getStatus());

		assertThrows(IllegalStateException.class,
			() -> scheduler.decideIntervention(run.getId(), "RETRY", "no"));
		assertThrows(IllegalStateException.class,
			() -> scheduler.decideIntervention(run.getId(), "REPLAN", "no"));
		assertThrows(IllegalStateException.class,
			() -> scheduler.decideIntervention(run.getId(), "ABORT", "no"));
	}

	private void approve(Plan plan) {
		PlanApprovalRequest approval = approval(plan);
		approval.approve("reviewer", NOW);
		currentApproval = approval;
		when(approvalService.get("approval-1")).thenReturn(approval);
	}

	private PlanApprovalRequest approval(Plan plan) {
		return new PlanApprovalRequest("approval-1", "request-1", plan, "hash", NOW);
	}

	private JobSubmissionResponse submit(TaskDefinition task, String jobId) {
		submissions.add(task);
		submittedJobIds.add(jobId);
		jobs.put(jobId, new ExecutionJob(jobId, task));
		return new JobSubmissionResponse(jobId, task.getId(), JobStatus.QUEUED);
	}

	private ExecutionJob job(int index) {
		return jobs.get(submittedJobIds.get(index));
	}

	private void succeed(ExecutionJob job, boolean withArtifact) {
		job.markSucceeded(result(true, withArtifact), "record-" + job.getId());
	}

	private ExecutionResult result(boolean success, boolean withArtifact) {
		ExecutionResult result = new ExecutionResult();
		result.setSuccess(success);
		if (withArtifact) {
			ExecutionArtifact artifact = new ExecutionArtifact();
			artifact.setType("text");
			artifact.setName("result");
			artifact.setMediaType("text/plain");
			result.setArtifacts(List.of(artifact));
		}
		return result;
	}

	private List<String> submittedStepIds() {
		return submissions.stream().map(task -> (String) task.getMetadata().get("stepId")).toList();
	}

	private Plan plan(List<PlanStep> steps, List<Dependency> dependencies) {
		return new Plan("plan-1", 1, "Execute plan", PlanStatus.DRAFT, steps, dependencies,
			snapshot(), NOW);
	}

	private PlanStep step(String id, boolean expectedArtifact) {
		List<ExpectedArtifact> artifacts = expectedArtifact
			? List.of(new ExpectedArtifact("text", "result", "text/plain", true, 1))
			: List.of();
		return new PlanStep(id, id, "Execute " + id, StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), null, null,
			Map.of("input", id), artifacts, new RetryPolicy(1, Duration.ZERO, List.of()),
			FailurePolicy.STOP_PLAN, false);
	}

	private PlanStep replanStep(String id) {
		return new PlanStep(id, id, "Execute " + id, StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), null, null,
			Map.of("input", id), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.REQUEST_REPLAN, false);
	}

	/** 3. 显式 targeted maven test step 缺 testClass → 仍 fail-closed（安全规则未削弱） */
	@Test
	void explicitTargetedMavenTestWithoutTargetStillFailsClosed() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		PlanStep mavenTest = new PlanStep("test", "Run targeted tests",
			"Run the targeted tests for the change", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), "deterministic", "maven", Map.of("command", "test"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		Plan plan = plan(List.of(mavenTest), List.of());
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		assertEquals(StepRunStatus.FAILED, run.getSteps().getFirst().getStatus());
		assertTrue(run.getSteps().getFirst().getError().contains(
			"requires an explicit test class target"),
			"无 testClass 的 maven test step 必须 fail-closed，实际="
				+ run.getSteps().getFirst().getError());
		verify(toolService, never()).execute(any());
	}

	/** FIX-READ-WRITE-EXECUTION-WORKSPACE-PREPARATION-V1：
	 * READ_WRITE PlanRun 在任何 STEP_ATTEMPT_STARTED 之前必须先准备好
	 * execution workspace（ensureReady 被调用），首个 TOOL_STEP 才能执行。 */
	@Test
	void readWriteRunPreparesExecutionWorkspaceBeforeFirstToolStep() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "search output content", null, 5, null));
		ExecutionWorkspaceService workspaceService = mock(ExecutionWorkspaceService.class);
		when(workspaceService.findByTaskId("request-1")).thenReturn(new ExecutionWorkspace(
			"ws-1", "request-1", "proj-1", "w-1",
			"/home/administrator/workspace/ai-dev-os",
			"/tmp/ai-dev-os-worktrees/task-request-1",
			"git-worktree", ExecutionWorkspaceStatus.READY, "base-rev", NOW, NOW));
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		scheduler.setExecutionWorkspaceService(workspaceService);

		Plan plan = planWithMetadata(
			List.of(preAiToolStep("tool", "search-results", "search.results")),
			List.of(), Map.of("executionMode", "READ_WRITE"));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		verify(workspaceService, times(1)).ensureReady(any());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
	}

	/** FIX-READ-WRITE-EXECUTION-WORKSPACE-PREPARATION-V1：
	 * workspace 准备失败必须 fail-closed：PlanRun FAILED，任何 step 不得被调度。 */
	@Test
	void readWriteRunFailsClosedWhenWorkspacePreparationFails() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		ExecutionWorkspaceService workspaceService = mock(ExecutionWorkspaceService.class);
		doThrow(new IllegalStateException("worktree create failed"))
			.when(workspaceService).ensureReady(any());
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		scheduler.setExecutionWorkspaceService(workspaceService);

		Plan plan = planWithMetadata(
			List.of(preAiToolStep("tool", "search-results", "search.results")),
			List.of(), Map.of("executionMode", "READ_WRITE"));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");

		assertEquals(PlanRunStatus.FAILED, run.getStatus());
		assertTrue(run.getError().contains("worktree create failed"),
			"PlanRun error 必须包含 workspace 准备失败原因，实际=" + run.getError());
		assertEquals(StepRunStatus.PENDING, run.getSteps().getFirst().getStatus(),
			"workspace 准备失败时任何 step 都不得被调度");
		verify(toolService, never()).execute(any());
	}

	/** FIX-READ-WRITE-EXECUTION-WORKSPACE-PREPARATION-V1：
	 * READ_ONLY run 不得触发 execution workspace 准备（语义不变）。 */
	@Test
	void readOnlyRunDoesNotPrepareExecutionWorkspace() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "search output content", null, 5, null));
		ExecutionWorkspaceService workspaceService = mock(ExecutionWorkspaceService.class);
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		scheduler.setExecutionWorkspaceService(workspaceService);

		Plan plan = planWithMetadata(
			List.of(preAiToolStep("tool", "search-results", "search.results")),
			List.of(), Map.of("executionMode", "READ_ONLY"));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();

		verify(workspaceService, never()).ensureReady(any());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().getFirst().getStatus());
	}

	/**
	 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：TOOL_STEP 必须能消费前置步骤 artifact
	 * （patch.apply 消费 AI 的 code-change-proposal）——resolveToolInputs 把
	 * inputArtifacts 解析为 inputKey→content 传入 ToolExecutionRequest。
	 */
	@Test
	void toolStepReceivesResolvedInputArtifactsFromPredecessor() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		java.util.concurrent.atomic.AtomicReference<ToolExecutionRequest> patchRequest =
			new java.util.concurrent.atomic.AtomicReference<>();
		when(toolService.execute(any())).thenAnswer(invocation -> {
			ToolExecutionRequest request = invocation.getArgument(0);
			if (request.tool() == DeterministicTool.PATCH) {
				patchRequest.set(request);
				return new ToolExecutionResult(DeterministicTool.PATCH, true, 0,
					"diff --git a/a.txt b/a.txt", null, 5, null);
			}
			return new ToolExecutionResult(DeterministicTool.SEARCH, true, 0,
				"src/Hello.java:9:Helo", null, 5, null);
		});
		ExecutionWorkspaceService workspaceService = mock(ExecutionWorkspaceService.class);
		when(workspaceService.findByTaskId("request-1")).thenReturn(new ExecutionWorkspace(
			"ws-1", "request-1", "proj-1", "w-1",
			"/home/administrator/workspace/ai-dev-os",
			"/tmp/ai-dev-os-worktrees/task-request-1",
			"git-worktree", ExecutionWorkspaceStatus.READY, "base-rev", NOW, NOW));
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		scheduler.setExecutionWorkspaceService(workspaceService);

		PlanStep search = preAiToolStep("step-1", "search-results", "search.results");
		PlanStep patch = new PlanStep("step-2", "Apply code change proposal", "Apply",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of(), List.of(new ArtifactReference("step-1", "search-results",
				"search.results", "proposal", true)),
			"deterministic", "patch", Map.of("command", "apply"),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, true,
			StepExecutionType.TOOL_STEP);
		Plan plan = planWithMetadata(List.of(search, patch),
			List.of(new Dependency("step-1", "step-2", true)),
			Map.of("executionMode", "READ_WRITE"));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();
		// 确定性 step 逐个 reconcile：第一轮执行 step-1，第二轮执行 step-2。
		scheduler.reconcile();

		assertEquals(PlanRunStatus.SUCCESS, run.getStatus(), run.getError());
		ToolExecutionRequest request = patchRequest.get();
		assertNotNull(request, "patch.apply TOOL_STEP 必须被调度执行");
		assertEquals("src/Hello.java:9:Helo", request.inputs().get("proposal"),
			"TOOL_STEP 必须收到前置步骤解析出的 input artifact 内容");
	}

	private Plan planWithMetadata(List<PlanStep> steps, List<Dependency> dependencies,
			Map<String, Object> plannerMetadata) {
		return new Plan("plan-1", 1, "Execute plan", PlanStatus.DRAFT, steps, dependencies,
			new PlanSnapshot(List.of(new PlanSnapshot.AgentSnapshot("coder", "codex",
				List.of("coding"), "workspace-write", true)), Set.of("coding"), List.of(),
				Set.of("codex"), "policy-v1", plannerMetadata), NOW);
	}

	@Test
	void failedRunRetryReexecutesOnlyFailedMavenStepWithTestClass() {
		// V1 Final Gate：FAILED run 允许 RETRY；retry 只重跑失败的 Maven test step，
		// 并从原 goal 提取 testClass 构造临时 PlanStep（不改原 plan、不重跑 SUCCESS AI step）
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.MAVEN, true, 0, "BUILD SUCCESS", null, 5, null));
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);

		// Plan：step-1 AI（SUCCESS）、step-2 maven test（FAILED，toolArguments 无 testClass）
		PlanStep aiStep = new PlanStep("code", "Modify code", "Modify the code",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding", "git"),
				List.of()), Map.of("sandbox", "workspace-write"), List.of(), null, null,
			Map.of(), List.of(new ExpectedArtifact("git-diff", "changes.patch",
				"text/plain", true, 1)), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN,
			false, null, true, StepExecutionType.AI_STEP);
		PlanStep mavenTest = new PlanStep("test", "Run targeted tests",
			"Run the targeted tests for the change", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), "deterministic", "maven", Map.of("command", "test"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		Plan plan = new Plan("plan-1", 1,
			"在 services/orchestrator/src/test/java/com/aidevos/orchestrator/smoke/ 下新增一个 V1FinalGateSmokeTest.java。",
			PlanStatus.DRAFT, List.of(aiStep, mavenTest), List.of(), snapshot(), NOW);

		StepRun aiRun = StepRun.restore("run-1:step:code", "code", List.of(),
			StepRunStatus.SUCCESS, null, NOW, NOW);
		StepRun testRun = StepRun.restore("run-1:step:test", "test", List.of(),
			StepRunStatus.FAILED, "Tool step failed: MAVEN (exit 1)", NOW, NOW);
		PlanRun run = PlanRun.restore("run-1", "approval-1", "task-1", plan,
			List.of(aiRun, testRun), NOW, PlanRunStatus.FAILED,
			"Tool step failed: MAVEN (exit 1)", NOW, NOW);
		runRepository.save(run);
		PlanApprovalRequest consumedApproval = approval(plan);
		consumedApproval.approve("reviewer", NOW);
		consumedApproval.consume();
		when(approvalService.get("approval-1")).thenReturn(consumedApproval);

		scheduler.decideIntervention("run-1", "RETRY", "targeted test retry");

		// 只执行失败的 Maven step，命令含 -Dtest=V1FinalGateSmokeTest
		org.mockito.ArgumentCaptor<ToolExecutionRequest> captor =
			org.mockito.ArgumentCaptor.forClass(ToolExecutionRequest.class);
		verify(toolService, times(1)).execute(captor.capture());
		ToolExecutionRequest request = captor.getValue();
		assertEquals(List.of("-Dtest=V1FinalGateSmokeTest", "test"), request.arguments());
		// 已 SUCCESS 的 AI step 不重新提交（jobService.submit 不调用）
		verify(jobService, never()).submit(any(), any());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(1).getStatus());
	}

	private PlanSnapshot snapshot() {
		return new PlanSnapshot(List.of(new PlanSnapshot.AgentSnapshot("coder", "codex",
			List.of("coding"), "workspace-write", true)), Set.of("coding"), List.of(),
			Set.of("codex"), "policy-v1", Map.of());
	}

	@Test
	void readWriteTaskMavenStepRunsInExecutionWorkspaceNotSource() {
		// V1 Final Gate 续修：READ_WRITE Task 存在 Execution Workspace 时，
		// MAVEN TOOL_STEP 必须在 worktree（Execution Workspace）下模块目录执行，
		// 绝不能使用 plannerMetadata 的 Source Workspace。
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.MAVEN, true, 0, "BUILD SUCCESS", null, 5, null));
		ExecutionWorkspaceService workspaceService = mock(ExecutionWorkspaceService.class);
		when(workspaceService.findByTaskId("task-1")).thenReturn(new ExecutionWorkspace(
			"ws-1", "task-1", "proj-1", "w-1",
			"/home/administrator/workspace/ai-dev-os",
			"/tmp/ai-dev-os-worktrees/task-1",
			"git-worktree", "ai-dev-os/task/task-1", ExecutionWorkspaceStatus.READY,
			"base-rev", NOW, NOW));
		InMemoryPlanRunRepository runRepository = new InMemoryPlanRunRepository();
		scheduler = new PlanScheduler(jobService, new StepTaskFactory(), approvalService,
			replanRequestService, runRepository, Clock.fixed(NOW, ZoneOffset.UTC));
		wireTool(toolService);
		scheduler.setExecutionWorkspaceService(workspaceService);

		// Plan：step-1 AI（SUCCESS）、step-2 maven test（FAILED）；plannerMetadata
		// 含 workspacePath=Source 主工作区 + executionMode=READ_WRITE
		PlanStep aiStep = new PlanStep("code", "Modify code", "Modify the code",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding", "git"),
				List.of()), Map.of("sandbox", "workspace-write"), List.of(), null, null,
			Map.of(), List.of(new ExpectedArtifact("git-diff", "changes.patch",
				"text/plain", true, 1)), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN,
			false, null, true, StepExecutionType.AI_STEP);
		PlanStep mavenTest = new PlanStep("test", "Run targeted tests",
			"Run the targeted tests for the change", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()), Map.of(),
			List.of(), "deterministic", "maven", Map.of("command", "test"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		Map<String, Object> metadata = new LinkedHashMap<>();
		metadata.put("workspacePath", "/home/administrator/workspace/ai-dev-os");
		metadata.put("executionMode", "READ_WRITE");
		PlanSnapshot snapshot = new PlanSnapshot(
			List.of(new PlanSnapshot.AgentSnapshot("coder", "codex", List.of("coding"),
				"workspace-write", true)), Set.of("coding"), List.of(), Set.of("codex"),
			"policy-v1", metadata);
		Plan plan = new Plan("plan-1", 1,
			"在 services/orchestrator/src/test/java/com/aidevos/orchestrator/smoke/ 下新增一个 V1FinalGateSmokeTest.java。",
			PlanStatus.DRAFT, List.of(aiStep, mavenTest), List.of(), snapshot, NOW);

		StepRun aiRun = StepRun.restore("run-1:step:code", "code", List.of(),
			StepRunStatus.SUCCESS, null, NOW, NOW);
		StepRun testRun = StepRun.restore("run-1:step:test", "test", List.of(),
			StepRunStatus.FAILED, "Tool step failed: MAVEN (exit 1)", NOW, NOW);
		PlanRun run = PlanRun.restore("run-1", "approval-1", "task-1", plan,
			List.of(aiRun, testRun), NOW, PlanRunStatus.FAILED,
			"Tool step failed: MAVEN (exit 1)", NOW, NOW);
		runRepository.save(run);
		PlanApprovalRequest consumedApproval = approval(plan);
		consumedApproval.approve("reviewer", NOW);
		consumedApproval.consume();
		when(approvalService.get("approval-1")).thenReturn(consumedApproval);

		scheduler.decideIntervention("run-1", "RETRY", "targeted test retry");

		// 只执行失败的 Maven step，且 workingDirectory 在 worktree 下，绝不用 Source Workspace
		org.mockito.ArgumentCaptor<ToolExecutionRequest> captor =
			org.mockito.ArgumentCaptor.forClass(ToolExecutionRequest.class);
		verify(toolService, times(1)).execute(captor.capture());
		ToolExecutionRequest request = captor.getValue();
		String wd = request.workdir();
		assertTrue(wd.startsWith("/tmp/ai-dev-os-worktrees/task-1"),
			"workingDirectory must be under execution workspace, got: " + wd);
		assertFalse(wd.startsWith("/home/administrator/workspace/ai-dev-os"),
			"must not use source workspace, got: " + wd);
		// 已 SUCCESS 的 AI step 不重新提交
		verify(jobService, never()).submit(any(), any());
		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(1).getStatus());
	}

	// ==================== TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：resolveInputs ExecutionRecord fallback ====================

	private PlanStep preAiToolStep(String id, String artifactType, String artifactName) {
		return new PlanStep(id, "Search", "Search", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding"), List.of()), Map.of(),
			List.of(), "deterministic", "search",
			Map.of("command", "search", "args", List.of("search", "ToolExecutionService")),
			List.of(new ExpectedArtifact(artifactType, artifactName, "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
	}

	private PlanStep aiConsumerStep(String id, String sourceStepId, String artifactType,
			String artifactName) {
		return new PlanStep(id, "Modify code", "Modify code", StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("sandbox", "workspace-write"),
			List.of(new ArtifactReference(sourceStepId, artifactType, artifactName,
				artifactName, true)),
			null, null, Map.of(),
			List.of(new ExpectedArtifact("git-diff", "changes.patch", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, true,
			StepExecutionType.AI_STEP);
	}

	/** 核心：TOOL_STEP 成功且无 job，AI_STEP 通过 ExecutionRecord.output fallback 收到真实 Tool 输出。 */
	@Test
	void toolStepOutputFallsBackToExecutionRecordForAiInput() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService, records);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "search output content", null, 5, null));

		Plan plan = plan(List.of(preAiToolStep("tool", "search-results", "search.results"),
			aiConsumerStep("ai", "tool", "search-results", "search.results")),
			List.of(new Dependency("tool", "ai", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();
		scheduler.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(1, submissions.size(), "只有 AI step 被 submit（TOOL_STEP 走 deterministic 无 job）");
		Map<?, ?> inputs = (Map<?, ?>) submissions.get(0).getParameters().get("inputs");
		assertTrue(inputs != null && inputs.containsKey("search.results"),
			"AI inputs 必须包含 search.results，实际=" + inputs);
		Map<?, ?> artifact = (Map<?, ?>) inputs.get("search.results");
		assertEquals("search output content", artifact.get("content"));
		assertEquals("tool", artifact.get("fromStepId"));
		assertEquals("search-results", artifact.get("type"));
		assertEquals("search.results", artifact.get("name"));
	}

	// PHASE-1A-CLOSURE：原"无 ExecutionRecord 可查"场景已不可达——TOOL_STEP 记录
	// 现由 ExecutionEngine 恒持久化（唯一写入者），fallback 永远可查；真正的
	// fail-closed 分支由 requiredArtifactFailsClosedWhenRecordOutputBlank 覆盖。
	/** 失败 2：ExecutionRecord 存在但 output 为空 → required artifact fail-closed。 */
	@Test
	void requiredArtifactFailsClosedWhenRecordOutputBlank() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService, records);
		// TOOL_STEP 成功但 output 为空字符串 → record.output 为空 → fallback 过滤掉
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "", null, 5, null));

		Plan plan = plan(List.of(preAiToolStep("tool", "search-results", "search.results"),
			aiConsumerStep("ai", "tool", "search-results", "search.results")),
			List.of(new Dependency("tool", "ai", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();
		scheduler.reconcile();

		assertEquals(StepRunStatus.SUCCESS, run.getSteps().get(0).getStatus());
		assertEquals(StepRunStatus.FAILED, run.getSteps().get(1).getStatus());
		assertTrue(run.getSteps().get(1).getError().contains("Required input artifact is unavailable"),
			"output 为空的 record 不得满足 required artifact，实际=" + run.getSteps().get(1).getError());
	}

	/** 失败 3：taskId 不匹配的 ExecutionRecord 不得被消费（不误用其他 Task 的结果）。 */
	@Test
	void fallbackDoesNotConsumeRecordFromOtherTask() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService, records);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "correct output", null, 5, null));

		// 预置一个 taskId 不匹配的 record（stepRunId 匹配也无法满足，taskId 必须一致）
		ExecutionRecord otherTask = new ExecutionRecord();
		otherTask.setId("other-task-record");
		otherTask.setTaskId("other-task");
		otherTask.setStepRunId("run-1:step:tool");
		otherTask.setOutput("WRONG CONTENT");
		otherTask.setExecutionType("TOOL_STEP");
		otherTask.setStatus("SUCCESS");
		records.save(otherTask);

		Plan plan = plan(List.of(preAiToolStep("tool", "search-results", "search.results"),
			aiConsumerStep("ai", "tool", "search-results", "search.results")),
			List.of(new Dependency("tool", "ai", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();
		scheduler.reconcile();

		Map<?, ?> inputs = (Map<?, ?>) submissions.get(0).getParameters().get("inputs");
		Map<?, ?> artifact = (Map<?, ?>) inputs.get("search.results");
		assertEquals("correct output", artifact.get("content"),
			"必须使用本 Task 的 record，不得误消费其他 Task 的 output");
	}

	/** 失败 4：stepRunId 不匹配的 ExecutionRecord 不得被绑定（不误用其他 step 的结果）。 */
	@Test
	void fallbackDoesNotBindRecordFromOtherStep() {
		ToolExecutionService toolService = mock(ToolExecutionService.class);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		wireTool(toolService, records);
		when(toolService.execute(any())).thenReturn(new ToolExecutionResult(
			DeterministicTool.SEARCH, true, 0, "correct output", null, 5, null));

		// 预置一个 stepRunId 不匹配的 record（taskId 相同也不满足，stepRunId 必须一致）
		ExecutionRecord otherStep = new ExecutionRecord();
		otherStep.setId("other-step-record");
		otherStep.setTaskId("request-1");
		otherStep.setStepRunId("run-1:step:other-step");
		otherStep.setOutput("WRONG CONTENT");
		otherStep.setExecutionType("TOOL_STEP");
		otherStep.setStatus("SUCCESS");
		records.save(otherStep);

		Plan plan = plan(List.of(preAiToolStep("tool", "search-results", "search.results"),
			aiConsumerStep("ai", "tool", "search-results", "search.results")),
			List.of(new Dependency("tool", "ai", true)));
		approve(plan);

		PlanRun run = scheduler.start("approval-1");
		scheduler.reconcile();
		scheduler.reconcile();

		Map<?, ?> inputs = (Map<?, ?>) submissions.get(0).getParameters().get("inputs");
		Map<?, ?> artifact = (Map<?, ?>) inputs.get("search.results");
		assertEquals("correct output", artifact.get("content"),
			"必须使用本 step 的 record，不得误绑定其他 step 的 output");
	}

	/** 失败 5：sourceJob 存在时仍优先走原 sourceJob 路径，fallback 不改变既有行为。 */
	@Test
	void sourceJobTakesPrecedenceOverFallback() {
		// source 是普通 AI step（有 job），job result 提供 artifact；
		// 同时 ExecutionRecord 也有同名 artifact → 必须优先用 sourceJob 的。
		PlanStep source = new PlanStep("source", "Source", "Produce evidence",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of(), List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("text", "result", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		PlanStep consumer = new PlanStep("consumer", "Consumer", "Use evidence",
			StepStatus.PLANNED, new AgentAssignment("coder", List.of("coding"), List.of()),
			Map.of("mode", "focused"),
			List.of(new ArtifactReference("source", "text", "result", "evidence", true)),
			null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false);
		InMemoryExecutionRecordRepository records = new InMemoryExecutionRecordRepository();
		// 预置一个匹配的 record（content 与 job artifact 不同）→ 不应被使用
		ExecutionRecord record = new ExecutionRecord();
		record.setId("record-source");
		record.setTaskId("request-1");
		record.setStepRunId("run-1:step:source");
		record.setOutput("FROM RECORD");
		record.setExecutionType("AI_STEP");
		record.setStatus("SUCCESS");
		records.save(record);

		Plan plan = plan(List.of(source, consumer),
			List.of(new Dependency("source", "consumer", true)));
		approve(plan);

		scheduler.start("approval-1");
		ExecutionResult sourceResult = result(true, true);
		sourceResult.getArtifacts().getFirst().setContent("FROM JOB");
		job(0).markSucceeded(sourceResult, "record-source");
		scheduler.reconcile();

		Map<?, ?> inputs = (Map<?, ?>) submissions.get(1).getParameters().get("inputs");
		Map<?, ?> evidence = (Map<?, ?>) inputs.get("evidence");
		assertEquals("FROM JOB", evidence.get("content"),
			"sourceJob 存在时必须优先走原路径，fallback 不得覆盖");
	}
}

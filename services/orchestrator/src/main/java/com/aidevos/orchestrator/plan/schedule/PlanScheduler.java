package com.aidevos.orchestrator.plan.schedule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.aidevos.orchestrator.approval.ApprovalStatus;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.execution.ExecutionBudget;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionLimits;
import com.aidevos.orchestrator.execution.ExecutionRecordRepository;
import com.aidevos.orchestrator.execution.ExecutionStateRepository;
import com.aidevos.orchestrator.execution.FailureClass;
import com.aidevos.orchestrator.execution.FailureClassifier;
import com.aidevos.orchestrator.execution.FailureResponse;
import com.aidevos.orchestrator.execution.FailureSeverity;
import com.aidevos.orchestrator.execution.InMemoryExecutionStateRepository;
import com.aidevos.orchestrator.execution.InterventionStatus;
import com.aidevos.orchestrator.execution.RecommendedAction;
import com.aidevos.orchestrator.execution.RunExecutionState;
import com.aidevos.orchestrator.execution.tool.DeterministicTool;
import com.aidevos.orchestrator.execution.tool.ToolExecutionRequest;
import com.aidevos.orchestrator.execution.tool.ToolExecutionResult;
import com.aidevos.orchestrator.execution.tool.ToolExecutionService;
import com.aidevos.orchestrator.execution.tool.ToolWorkingDirectoryResolver;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.execution.system.SystemActionContext;
import com.aidevos.orchestrator.execution.system.SystemActionResult;
import com.aidevos.orchestrator.execution.system.SystemStepService;
import com.aidevos.orchestrator.human.HumanApproval;
import com.aidevos.orchestrator.human.HumanApprovalRepository;
import com.aidevos.orchestrator.human.HumanApprovalStatus;
import com.aidevos.orchestrator.execution.ExecutionArtifact;
import com.aidevos.orchestrator.execution.ExecutionResult;
import com.aidevos.orchestrator.job.ExecutionJob;
import com.aidevos.orchestrator.job.JobService;
import com.aidevos.orchestrator.job.JobStatus;
import com.aidevos.orchestrator.job.JobSubmissionResponse;
import com.aidevos.orchestrator.model.TaskDefinition;
import com.aidevos.orchestrator.model.ExecutionRecord;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.ExpectedArtifact;
import com.aidevos.orchestrator.plan.ExecutablePlanGuard;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.PlanRunStatus;
import com.aidevos.orchestrator.plan.run.StepAttempt;
import com.aidevos.orchestrator.plan.run.StepRun;
import com.aidevos.orchestrator.plan.run.StepRunStatus;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.plan.run.InMemoryPlanRunRepository;
import com.aidevos.orchestrator.planner.NaturalGoalClassifier;
import com.aidevos.orchestrator.planner.replan.ReplanRequestService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class PlanScheduler {

	private static final long POLL_MILLIS = 25;
	private static final Duration COORDINATOR_LEASE = Duration.ofSeconds(30);

	private final JobService jobService;
	private final StepTaskFactory taskFactory;
	private final PlanApprovalService approvalService;
	private final ReplanRequestService replanRequestService;
	private final Clock clock;
	private final PlanRunRepository runRepository;
	private final AuditService auditService;
	private final String coordinatorId = "scheduler-" + UUID.randomUUID();
	private volatile ToolExecutionService toolExecutionService;
	private volatile ExecutionWorkspaceService executionWorkspaceService;
	private volatile SystemStepService systemStepService;
	private volatile ExecutionRecordRepository executionRecordRepository;
	private volatile HumanApprovalRepository humanApprovalRepository;
	private volatile ExecutionStateRepository executionStateRepository =
		new InMemoryExecutionStateRepository();
	private final ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor(
		Thread.ofPlatform().daemon().name("plan-run-monitor").factory());

	@Autowired(required = false)
	public void setToolExecutionService(ToolExecutionService service) {
		this.toolExecutionService = service;
	}

	@Autowired(required = false)
	public void setSystemStepService(SystemStepService service) {
		this.systemStepService = service;
	}

	@Autowired(required = false)
	public void setExecutionWorkspaceService(ExecutionWorkspaceService service) {
		this.executionWorkspaceService = service;
	}

	@Autowired(required = false)
	public void setExecutionRecordRepository(ExecutionRecordRepository repository) {
		this.executionRecordRepository = repository;
	}

	@Autowired(required = false)
	public void setHumanApprovalRepository(HumanApprovalRepository repository) {
		this.humanApprovalRepository = repository;
	}

	@Autowired(required = false)
	public void setExecutionStateRepository(ExecutionStateRepository repository) {
		if (repository != null) {
			this.executionStateRepository = repository;
		}
	}

	public PlanScheduler(JobService jobService, StepTaskFactory taskFactory,
			PlanApprovalService approvalService, ReplanRequestService replanRequestService) {
		this(jobService, taskFactory, approvalService, replanRequestService,
			new InMemoryPlanRunRepository(), Clock.systemUTC(), AuditService.noop());
	}

	@Autowired
	public PlanScheduler(JobService jobService, StepTaskFactory taskFactory,
			PlanApprovalService approvalService, ReplanRequestService replanRequestService,
			PlanRunRepository runRepository, AuditService auditService) {
		this(jobService, taskFactory, approvalService, replanRequestService,
			runRepository, Clock.systemUTC(), auditService);
	}

	PlanScheduler(JobService jobService, StepTaskFactory taskFactory,
			PlanApprovalService approvalService, ReplanRequestService replanRequestService,
			Clock clock) {
		this(jobService, taskFactory, approvalService, replanRequestService,
			new InMemoryPlanRunRepository(), clock, AuditService.noop());
	}

	PlanScheduler(JobService jobService, StepTaskFactory taskFactory,
			PlanApprovalService approvalService, ReplanRequestService replanRequestService,
			PlanRunRepository runRepository, Clock clock) {
		this(jobService, taskFactory, approvalService, replanRequestService, runRepository, clock,
			AuditService.noop());
	}

	PlanScheduler(JobService jobService, StepTaskFactory taskFactory,
			PlanApprovalService approvalService, ReplanRequestService replanRequestService,
			PlanRunRepository runRepository, Clock clock, AuditService auditService) {
		this.jobService = jobService;
		this.taskFactory = taskFactory;
		this.approvalService = approvalService;
		this.replanRequestService = replanRequestService;
		this.clock = clock;
		this.runRepository = runRepository;
		this.auditService = auditService;
	}

	@PostConstruct
	void startMonitor() {
		monitor.scheduleWithFixedDelay(this::safeReconcile, POLL_MILLIS, POLL_MILLIS,
			TimeUnit.MILLISECONDS);
	}

	public synchronized PlanRun start(String approvalId) {
		PlanApprovalRequest approval = approvalService.get(approvalId);
		if (approval == null) {
			throw new IllegalArgumentException("Plan approval not found: " + approvalId);
		}
		if (runRepository.findRunIdByApproval(approvalId) != null) {
			throw new IllegalStateException("Plan approval has already started a run");
		}
		if (approval.getStatus() == ApprovalStatus.CONSUMED) {
			throw new IllegalStateException("Plan approval has already been consumed");
		}
		if (approval.getStatus() != ApprovalStatus.APPROVED) {
			throw new IllegalStateException("Plan must be approved before execution");
		}
		Plan plan = approval.getPlan();
		ExecutablePlanGuard.requireExecutable(plan);
		String runId = runId(approvalId);
		List<StepRun> stepRuns = plan.steps().stream()
			.map(step -> new StepRun(stepRunId(runId, step.id()), step.id()))
			.toList();
		PlanRun run = new PlanRun(runId, approvalId, approval.getRequestId(), plan, stepRuns,
			Instant.now(clock));
		PlanRun stored = runRepository.createIfAbsent(approvalId, run);
		if (stored != run) {
			throw new IllegalStateException("Plan approval has already started a run");
		}
		Instant now = Instant.now(clock);
		Optional<PlanRun> claimed = runRepository.claimCoordinator(runId, coordinatorId, now,
			COORDINATOR_LEASE);
		if (claimed.isEmpty()) {
			unregister(approvalId, runId);
			throw new IllegalStateException("Plan run coordinator is held by another instance");
		}
		PlanRun current = claimed.get();
		long token = current.getCoordinatorToken();
		int claimedVersion = current.getVersion();
		boolean consumedApproval = false;
		try {
			PlanApprovalRequest consumedRequest = approvalService.consume(approvalId);
			if (consumedRequest.getStatus() != ApprovalStatus.CONSUMED) {
				throw new IllegalStateException("Plan approval was not consumed");
			}
			consumedApproval = true;
			auditService.planRunCreated(current);
			PlanRunStatus before = current.getStatus();
			current.markRunning(now);
			advance(current);
			runRepository.saveIfUnchanged(current, claimedVersion);
			auditService.planRunTransition(current, before.name(), current.getStatus().name());
		}
		catch (RuntimeException exception) {
			if (!consumedApproval) {
				unregister(approvalId, runId);
			}
			throw exception;
		}
		finally {
			runRepository.releaseCoordinator(runId, coordinatorId, token);
		}
		return current;
	}

	private void unregister(String approvalId, String runId) {
		runRepository.remove(approvalId, runId);
	}

	public PlanRun get(String runId) {
		return runRepository.get(runId);
	}

	public List<PlanRun> getAll() {
		return runRepository.getAll();
	}

	public RunExecutionState executionState(String runId) {
		if (executionStateRepository == null) {
			return null;
		}
		return executionStateRepository.get(runId);
	}

	/**
	 * Single human intervention entry point for a NEEDS_INTERVENTION run.
	 * RETRY resumes the failed step without clearing historical attempt
	 * budgets, REPLAN follows the bounded replan path and ABORT terminates
	 * the run permanently. The recommended action is never executed
	 * automatically.
	 */
	public PlanRun decideIntervention(String runId, String action, String comment) {
		PlanRun run = runRepository.get(runId);
		if (run == null) {
			throw new IllegalArgumentException("Plan run not found: " + runId);
		}
		String normalized = action == null ? "" : action.trim().toUpperCase();
		return switch (normalized) {
			case "RETRY" -> retryIntervention(run, comment);
			case "REPLAN" -> replanIntervention(run, comment);
			case "ABORT" -> abortIntervention(run, comment);
			default -> throw new IllegalArgumentException(
				"Unsupported intervention action: " + action);
		};
	}

	private PlanRun retryIntervention(PlanRun run, String comment) {
		// V1 Final Gate：仅 RETRY 场景允许从 FAILED 恢复（只重跑失败 step）；
		// REPLAN/ABORT 等其他干预语义保持原样（仅 NEEDS_INTERVENTION）
		requireRetryable(run);
		RunExecutionState state = executionState(run);
		ExecutionLimits limits = ExecutionLimits.resolve(plannerMetadata(run));
		String exceeded = limits.exceeded(state);
		if (exceeded != null) {
			throw new IllegalStateException("Execution budget exhausted: " + exceeded);
		}
		StepRun step = run.getSteps().stream()
			.filter(candidate -> candidate.getStatus() == StepRunStatus.FAILED)
			.reduce((first, second) -> second)
			.orElseThrow(() -> new IllegalStateException("No failed step to retry"));
		PlanStep definition = step(run.getPlan(), step.getStepId());
		// V1 Final Gate：retry 复用旧 PlanStep metadata；若失败的 maven test step 缺 testClass，
		// 从原 run goal 提取并构造临时 definition（仅本次 retry，不修改原 Plan Snapshot）；
		// 无法可靠提取时保持 fail closed（由 arguments() 拒绝全量）
		definition = enrichRetryTestClass(definition, run.getPlan().goal());
		Instant now = Instant.now(clock);
		String failureClass = state.getLastFailureClass();
		String previousSeverity = state.getLastSeverity();
		StepAttempt attempt = step.restartForRetry(
			attemptId(run.getId(), step.getStepId(), step.getAttempts().size() + 1), now);
		state.resetConsecutiveFailures();
		state.setInterventionStatus(InterventionStatus.NONE.name());
		state.incrementTotalAttempts();
		StepExecutionType executionType = definition.executionType();
		boolean toolOrSystem = executionType == StepExecutionType.TOOL_STEP
			|| executionType == StepExecutionType.SYSTEM_STEP;
		if (toolOrSystem) {
			state.incrementToolAttempts();
		}
		else {
			state.incrementAiAttempts();
		}
		executionStateRepository.save(state);
		auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_RETRY, run, step, attempt,
			run.getStatus().name(), "RUNNING",
			comment == null || comment.isBlank() ? "Human retry" : comment,
			interventionMetadata(state, "RETRY", failureClass, previousSeverity, comment));
		run.markRunning(now);
		try {
			if (executionType == StepExecutionType.SYSTEM_STEP) {
				executeSystemStep(run, definition, step, attempt);
				if (step.getStatus() == StepRunStatus.SUCCESS) {
					advance(run);
				}
			}
			else if (executionType == StepExecutionType.TOOL_STEP) {
				executeDeterministicStep(run, definition, step, attempt);
				if (step.getStatus() == StepRunStatus.SUCCESS) {
					advance(run);
				}
			}
			else if (executionType == StepExecutionType.HUMAN_GATE) {
				throw new IllegalStateException("Human gate step cannot be retried automatically");
			}
			else {
				TaskDefinition task = taskFactory.create(run, definition, step, attempt,
					resolveInputs(run, definition));
				JobSubmissionResponse submission = jobService.submit(task,
					jobId(attempt.getId()));
				attempt.bindJob(submission.jobId());
				auditService.stepEvent(EventType.STEP_JOB_BOUND, run, step, attempt,
					attempt.getStatus().name(), attempt.getStatus().name());
			}
		}
		catch (RuntimeException exception) {
			fail(run, step, attempt, errorMessage(exception), null, null, false);
		}
		runRepository.save(run);
		return run;
	}

	private PlanRun replanIntervention(PlanRun run, String comment) {
		requireIntervention(run);
		RunExecutionState state = executionState(run);
		ExecutionLimits limits = ExecutionLimits.resolve(plannerMetadata(run));
		if (limits.exceeded(state) != null
				|| state.getReplanAttempts() >= limits.maxReplanAttempts()) {
			throw new IllegalStateException("Replan budget exhausted");
		}
		StepRun step = run.getSteps().stream()
			.filter(candidate -> candidate.getStatus() == StepRunStatus.FAILED)
			.reduce((first, second) -> second)
			.orElseThrow(() -> new IllegalStateException("No failed step to replan"));
		Instant now = Instant.now(clock);
		String failureClass = state.getLastFailureClass();
		String previousSeverity = state.getLastSeverity();
		state.incrementReplanAttempts();
		state.setInterventionStatus(InterventionStatus.NONE.name());
		state.setRecommendedAction(RecommendedAction.REPLAN.name());
		executionStateRepository.save(state);
		String reason = comment == null || comment.isBlank()
			? "Human requested replan" : "Human requested replan: " + comment;
		replanRequestService.create(run, step, null, reason, false);
		auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REPLAN, run, step, null,
			run.getStatus().name(), PlanRunStatus.REPLAN_REQUIRED.name(), reason,
			interventionMetadata(state, "REPLAN", failureClass, previousSeverity, comment));
		run.markReplanRequired(reason, now);
		runRepository.save(run);
		return run;
	}

	private PlanRun abortIntervention(PlanRun run, String comment) {
		if (run.getStatus() == PlanRunStatus.ABORTED) {
			return run;
		}
		requireIntervention(run);
		RunExecutionState state = executionState(run);
		Instant now = Instant.now(clock);
		String failureClass = state.getLastFailureClass();
		String previousSeverity = state.getLastSeverity();
		String reason = comment == null || comment.isBlank()
			? "Aborted by human" : "Aborted by human: " + comment;
		auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_ABORT, run, null, null,
			run.getStatus().name(), PlanRunStatus.ABORTED.name(), reason,
			interventionMetadata(state, "ABORT", failureClass, previousSeverity, comment));
		run.markAborted(reason, now);
		runRepository.save(run);
		return run;
	}

	private void requireRetryable(PlanRun run) {
		PlanRunStatus status = run.getStatus();
		if (status != PlanRunStatus.NEEDS_INTERVENTION && status != PlanRunStatus.FAILED) {
			throw new IllegalStateException(
				"Plan run cannot be retried from state: " + status);
		}
	}

	private void requireIntervention(PlanRun run) {
		if (run.getStatus() != PlanRunStatus.NEEDS_INTERVENTION) {
			throw new IllegalStateException(
				"Plan run is not waiting for intervention: " + run.getId());
		}
	}

	/**
	 * V1 Final Gate：retry 时若失败的 Maven test TOOL_STEP 缺 testClass，
	 * 从原 run goal 结构化提取测试类并构造临时 PlanStep（仅本次 retry 生效）。
	 * 提取不到 → 返回原 definition（保持 fail closed，绝不退化成全量 mvn test）。
	 */
	private PlanStep enrichRetryTestClass(PlanStep definition, String goal) {
		if (!"maven".equals(definition.toolName())) {
			return definition;
		}
		Object command = definition.toolArguments().get("command");
		if (!"test".equals(command)) {
			return definition;
		}
		if (definition.toolArguments().containsKey("testClass")) {
			return definition; // 已有 testClass，无需补充
		}
		String testClass = NaturalGoalClassifier.extractTestTarget(goal).orElse(null);
		if (testClass == null || testClass.isBlank()) {
			return definition; // 无法可靠提取 → 保持 fail closed
		}
		Map<String, Object> args = new LinkedHashMap<>(definition.toolArguments());
		args.put("testClass", testClass);
		return new PlanStep(definition.id(), definition.name(), definition.description(),
			definition.status(), definition.assignment(), definition.parameters(),
			definition.inputArtifacts(), definition.toolProviderId(), definition.toolName(),
			args, definition.expectedArtifacts(), definition.retryPolicy(),
			definition.failurePolicy(), definition.skipApproval(), definition.operation(),
			definition.requiresWorkspaceChange(), definition.executionType());
	}

	private Map<String, Object> interventionMetadata(RunExecutionState state, String action,
			String failureClass, String previousSeverity, String comment) {
		Map<String, Object> metadata = new java.util.LinkedHashMap<>();
		metadata.put("runId", state.getRunId());
		metadata.put("failureClass", failureClass == null ? "" : failureClass);
		metadata.put("previousSeverity", previousSeverity == null ? "" : previousSeverity);
		metadata.put("action", action);
		metadata.put("comment", comment == null ? "" : comment);
		metadata.put("totalAttempts", state.getTotalAttempts());
		metadata.put("aiAttempts", state.getAiAttempts());
		metadata.put("toolAttempts", state.getToolAttempts());
		metadata.put("repairAttempts", state.getRepairAttempts());
		metadata.put("replanAttempts", state.getReplanAttempts());
		metadata.put("consecutiveFailures", state.getConsecutiveFailures());
		return metadata;
	}

	public void reconcile() {
		for (PlanRun run : new ArrayList<>(runRepository.getAll())) {
			reconcile(run);
		}
	}

	private void safeReconcile() {
		try {
			reconcile();
		}
		catch (RuntimeException ignored) {
			// An individual run is transitioned to FAILED by reconcile whenever possible.
		}
	}

	private void reconcile(PlanRun run) {
		if (terminal(run.getStatus())) {
			return;
		}
		Instant now = Instant.now(clock);
		Optional<PlanRun> claimed = runRepository.claimCoordinator(run.getId(), coordinatorId,
			now, COORDINATOR_LEASE);
		if (claimed.isEmpty()) {
			return;
		}
		PlanRun current = claimed.get();
		long token = current.getCoordinatorToken();
		int claimedVersion = current.getVersion();
		try {
			consumeApprovalIfPending(current);
			PlanRunStatus beforeStatus = current.getStatus();
			try {
				String exceeded = exceededLimit(current);
				if (exceeded != null) {
					RunExecutionState state = executionState(current);
					stopForLimit(current, null, null, exceeded, null, state);
					return;
				}
				StepRun active = activeStep(current);
				if (active == null) {
					advance(current);
					return;
				}
				StepAttempt attempt = active.getCurrentAttempt();
				ExecutionJob job = attempt == null || attempt.getJobId() == null
					? null : jobService.get(attempt.getJobId());
				if (job == null) {
					if (attempt != null) {
				StepExecutionType executionType = step(current.getPlan(),
					active.getStepId()).executionType();
				if (executionType == null || executionType == StepExecutionType.AI_STEP) {
					repairMissingJob(current, active, attempt);
					return;
				}
				if (executionType == StepExecutionType.HUMAN_GATE) {
					completeHumanGateIfDecided(current, active, attempt);
					return;
				}
				if (active.getStatus() == StepRunStatus.RUNNING) {
					// A deterministic step left RUNNING by a crash window is
					// re-run without an LLM; HUMAN_GATE stays paused.
					PlanStep definition = step(current.getPlan(), active.getStepId());
					if (definition.executionType() == StepExecutionType.SYSTEM_STEP) {
						executeSystemStep(current, definition, active, attempt);
					}
					else {
						executeDeterministicStep(current, definition, active, attempt);
					}
						}
						return;
					}
					fail(current, active, attempt, "Submitted job not found", null, null, false);
					return;
				}
				if (job.getStatus() == JobStatus.WAITING_APPROVAL) {
					String from = active.getStatus().name();
					attempt.markWaitingApproval();
					active.markWaitingApproval();
					current.markWaitingApproval();
					if (!from.equals(active.getStatus().name())) {
						auditService.stepEvent(EventType.STEP_WAITING_APPROVAL, current, active,
							attempt, from, active.getStatus().name());
					}
					return;
				}
				if (job.getStatus() == JobStatus.QUEUED || job.getStatus() == JobStatus.RUNNING) {
					String from = active.getStatus().name();
					attempt.markRunning();
					active.markRunning();
					current.markRunning(Instant.now(clock));
					if (StepRunStatus.WAITING_APPROVAL.name().equals(from)) {
						auditService.stepEvent(EventType.STEP_RESUMED, current, active, attempt,
							from, active.getStatus().name());
					}
					return;
				}
				if (job.getStatus() == JobStatus.FAILED) {
					fail(current, active, attempt, job.getErrorMessage(),
						job.getExecutionRecordId(), job, false);
					return;
				}
				if (!resultSatisfies(current, active, job.getResult())) {
					String artifactFailure = artifactFailureMessage(current, active, job.getResult());
					String artifactErrorCode = artifactFailure.startsWith("EXPECTED_WORKSPACE_CHANGE_NOT_FOUND")
						? "EXPECTED_WORKSPACE_CHANGE_NOT_FOUND" : "ARTIFACT_CONTRACT_MISMATCH";
					auditService.executionFlow("ARTIFACT_GATE_FAILED", current.getOriginalTaskId(), current.getId(),
						active.getId(), job.getId(), job.getApprovalId(),
						attempt.getId(), job.getExecutionRecordId(), null, null,
						job.getStatus().name(), "FAILED", artifactFailure, artifactErrorCode);
					fail(current, active, attempt, artifactFailure,
						job.getExecutionRecordId(), job, true);
					return;
				}
				auditService.executionFlow("ARTIFACT_GATE_PASSED", current.getOriginalTaskId(), current.getId(),
					active.getId(), job.getId(), job.getApprovalId(), attempt.getId(),
					job.getExecutionRecordId(), null, null, job.getStatus().name(), "SUCCESS",
					"expected artifacts satisfied", null);
				RunExecutionState successState = executionState(current);
				successState.resetConsecutiveFailures();
				executionStateRepository.save(successState);
				attempt.markSuccess(job.getExecutionRecordId(), now);
				active.markSuccess(now);
				auditService.stepEvent(EventType.STEP_SUCCEEDED, current, active, attempt, "RUNNING",
					active.getStatus().name());
				advance(current);
			}
			finally {
				if (runRepository.saveIfUnchanged(current, claimedVersion)) {
					auditService.planRunTransition(current, beforeStatus.name(),
						current.getStatus().name());
				}
			}
		}
		finally {
			runRepository.releaseCoordinator(current.getId(), coordinatorId, token);
		}
	}

	private void advance(PlanRun run) {
		if (run.getSteps().stream().allMatch(step -> step.getStatus() == StepRunStatus.SUCCESS)) {
			run.markSuccess(Instant.now(clock));
			return;
		}
		try {
			prepareExecutionWorkspace(run);
		}
		catch (RuntimeException exception) {
			run.markFailed(errorMessage(exception), Instant.now(clock));
			return;
		}
		String exceeded = exceededLimit(run);
		if (exceeded != null) {
			RunExecutionState state = executionState(run);
			stopForLimit(run, null, null, exceeded, null, state);
			return;
		}
		StepRun next = run.getSteps().stream()
			.filter(step -> step.getStatus() == StepRunStatus.PENDING)
			.filter(step -> dependenciesSucceeded(run, step.getStepId()))
			.findFirst().orElse(null);
		if (next == null) {
			run.markFailed("No executable step remains", Instant.now(clock));
			return;
		}
		PlanStep definition = step(run.getPlan(), next.getStepId());
		int attemptNumber = next.getAttempts().size() + 1;
		StepAttempt attempt = next.startAttempt(
			attemptId(run.getId(), next.getStepId(), attemptNumber), Instant.now(clock));
		auditService.stepEvent(EventType.STEP_ATTEMPT_STARTED, run, next, attempt, "PENDING",
			next.getStatus().name());
		StepExecutionType executionType = definition.executionType();
		boolean toolOrSystem = executionType == StepExecutionType.TOOL_STEP
			|| executionType == StepExecutionType.SYSTEM_STEP;
		if (toolOrSystem || executionType != StepExecutionType.HUMAN_GATE) {
			RunExecutionState state = executionState(run);
			state.incrementTotalAttempts();
			if (toolOrSystem) {
				state.incrementToolAttempts();
			}
			else {
				state.incrementAiAttempts();
			}
			executionStateRepository.save(state);
		}
		try {
			if (definition.executionType() == StepExecutionType.SYSTEM_STEP) {
				executeSystemStep(run, definition, next, attempt);
			}
			else if (definition.executionType() == StepExecutionType.TOOL_STEP) {
				executeDeterministicStep(run, definition, next, attempt);
			}
			else if (definition.executionType() == StepExecutionType.HUMAN_GATE) {
				pauseForHumanGate(run, next, attempt);
			}
			else {
				TaskDefinition task = taskFactory.create(run, definition, next, attempt,
					resolveInputs(run, definition));
				JobSubmissionResponse submission = jobService.submit(task, jobId(attempt.getId()));
				attempt.bindJob(submission.jobId());
				auditService.stepEvent(EventType.STEP_JOB_BOUND, run, next, attempt,
					attempt.getStatus().name(), attempt.getStatus().name());
			}
		}
		catch (RuntimeException exception) {
			fail(run, next, attempt, errorMessage(exception), null, null, false);
		}
	}

	/**
	 * Runs a TOOL_STEP without an LLM through the deterministic executor.
	 * The tool is retried up to the budget maxToolRetries and the outcome is
	 * persisted as an ExecutionRecord with a FailureClass.
	 */
	private void executeDeterministicStep(PlanRun run, PlanStep definition, StepRun step,
			StepAttempt attempt) {
		if (toolExecutionService == null) {
			throw new IllegalStateException("Deterministic tool execution service unavailable");
		}
		ExecutionBudget budget = ExecutionBudget.resolve(plannerMetadata(run));
		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：TOOL_STEP 消费前置步骤 artifact
		// （如 patch.apply 消费 AI 的 code-change-proposal），经 inputArtifacts 解析。
		Map<String, String> inputs = resolveToolInputs(run, definition);
		ToolExecutionRequest request = ToolExecutionRequest.of(deterministicTool(definition),
			arguments(definition), stepWorkingDirectory(definition, workspacePath(run)),
			stepTimeout(definition), Map.of(), inputs);
		ToolExecutionResult result = null;
		int maxRetries = Math.max(0, budget.maxToolRetries());
		for (int attemptNumber = 0; attemptNumber <= maxRetries; attemptNumber++) {
			result = toolExecutionService.execute(request);
			if (result.success() || !FailureClassifier.isRetryable(result.failureClass())) {
				break;
			}
			RunExecutionState state = executionState(run);
			FailureClass failureClass = result.failureClass();
			state.recordFailure(failureClass, FailureClassifier.severity(failureClass),
				FailureResponse.RETRY_TOOL, attemptNumber + 1, maxRetries + 1,
				toolFailureMessage(result));
			executionStateRepository.save(state);
			auditService.guardrailEvent(EventType.EXECUTION_RETRY, run, step, attempt,
				"RUNNING", "RETRY",
				"Tool retry " + (attemptNumber + 1) + "/" + (maxRetries + 1),
				failureMetadata(state));
		}
		ExecutionRecord record = persistToolRecord(run, definition, step, attempt, result, budget,
			request.workdir());
		String recordId = record == null ? null : record.getId();
		Instant now = Instant.now(clock);
		if (result.success()) {
			RunExecutionState state = executionState(run);
			state.resetConsecutiveFailures();
			executionStateRepository.save(state);
			attempt.markSuccess(recordId, now);
			step.markSuccess(now);
			auditService.stepEvent(EventType.STEP_SUCCEEDED, run, step, attempt, "RUNNING",
				step.getStatus().name());
		}
		else {
			fail(run, step, attempt, toolFailureMessage(result), recordId, null, false);
		}
	}

	/**
	 * Runs a SYSTEM_STEP without an LLM, an external tool or an AI job through
	 * the system action allowlist. Unknown or unregistered actions fail
	 * closed; the outcome is audited and the step/run lifecycle is persisted.
	 */
	private void executeSystemStep(PlanRun run, PlanStep definition, StepRun step,
			StepAttempt attempt) {
		if (systemStepService == null) {
			throw new IllegalStateException("System step service unavailable");
		}
		String actionName = systemActionName(definition);
		SystemActionContext context = new SystemActionContext(run.getOriginalTaskId(),
			metadataString(run, "projectId"), workspacePath(run), run.getId(),
			step.getId(), attempt.getId(), Map.copyOf(definition.parameters()));
		SystemActionResult result = systemStepService.execute(actionName, context);
		String recordedId = result.metadata().get("recordId") instanceof String id
			&& !id.isBlank() ? id : null;
		ExecutionRecord record = recordedId == null
			? persistSystemRecord(run, definition, step, attempt, result) : null;
		String recordId = recordedId != null ? recordedId
			: record == null ? null : record.getId();
		Instant now = Instant.now(clock);
		if (result.success()) {
			RunExecutionState state = executionState(run);
			state.resetConsecutiveFailures();
			executionStateRepository.save(state);
			attempt.markSuccess(recordId, now);
			step.markSuccess(now);
			auditService.stepEvent(EventType.STEP_SUCCEEDED, run, step, attempt, "RUNNING",
				step.getStatus().name());
		}
		else {
			fail(run, step, attempt, result.message(), recordId, null, false);
		}
	}

	private String systemActionName(PlanStep definition) {
		Object action = definition.parameters() == null ? null
			: definition.parameters().get("action");
		if (action instanceof String text && !text.isBlank()) {
			return text;
		}
		return definition.toolName();
	}

	private String metadataString(PlanRun run, String key) {
		Object value = plannerMetadata(run).get(key);
		return value == null ? "" : String.valueOf(value);
	}

	private ExecutionRecord persistSystemRecord(PlanRun run, PlanStep definition, StepRun step,
			StepAttempt attempt, SystemActionResult result) {
		if (executionRecordRepository == null) {
			return null;
		}
		ExecutionRecord record = new ExecutionRecord();
		record.setId("system-" + UUID.randomUUID());
		record.setExecutionId(record.getId());
		record.setTaskId(run.getOriginalTaskId());
		record.setAgentName(definition.assignment() == null ? null
			: definition.assignment().agentName());
		record.setExecutorName("system");
		record.setOperation(systemActionName(definition));
		record.setStatus(result.success() ? "SUCCESS" : "FAILED");
		record.setMessage(result.success() ? "System step succeeded" : "System step failed");
		record.setOutput(result.message());
		record.setErrorCode(result.success() ? null : "SYSTEM_STEP_FAILED");
		record.setPlanRunId(run.getId());
		record.setStepRunId(step.getId());
		record.setAttemptId(attempt.getId());
		record.setWorkspace(workspacePath(run));
		record.setExecutionType(StepExecutionType.SYSTEM_STEP.name());
		record.setValidationProfile(ExecutionBudget.resolve(plannerMetadata(run))
			.validationProfile().name());
		Instant now = Instant.now(clock);
		record.setStartedAt(now);
		record.setCompletedAt(now);
		executionRecordRepository.save(record);
		return record;
	}

	/**
	 * A HUMAN_GATE step pauses the run for external approval without calling
	 * an LLM or submitting a job.
	 */
	private void pauseForHumanGate(PlanRun run, StepRun step, StepAttempt attempt) {
		String from = step.getStatus().name();
		attempt.markWaitingApproval();
		step.markWaitingApproval();
		run.markWaitingApproval();
		ensureHumanGateApproval(run, step);
		if (!from.equals(step.getStatus().name())) {
			auditService.stepEvent(EventType.STEP_WAITING_APPROVAL, run, step, attempt, from,
				step.getStatus().name());
		}
	}

	/**
	 * Creates the PENDING human gate approval for a paused HUMAN_GATE step.
	 * The approval id is deterministic (runId + stepId) so retries and
	 * reconcile ticks never create a duplicate.
	 */
	private void ensureHumanGateApproval(PlanRun run, StepRun step) {
		if (humanApprovalRepository == null) {
			return;
		}
		String approvalId = humanGateApprovalId(run, step);
		if (humanApprovalRepository.get(approvalId) != null) {
			return;
		}
		humanApprovalRepository.save(new HumanApproval(approvalId, run.getOriginalTaskId(),
			null, null, step.getStepId(), HumanApprovalStatus.PENDING, "plan-scheduler",
			null, null, Instant.now(clock), null));
	}

	/**
	 * Applies a human decision to a paused HUMAN_GATE step: APPROVED resumes
	 * the step (and the run) and advances to the next step; REJECTED
	 * terminates the step and the run. Idempotent for repeated calls.
	 */
	private void completeHumanGateIfDecided(PlanRun run, StepRun step, StepAttempt attempt) {
		if (humanApprovalRepository == null || step.getStatus() != StepRunStatus.WAITING_APPROVAL) {
			return;
		}
		HumanApproval approval = humanApprovalRepository.get(humanGateApprovalId(run, step));
		if (approval == null) {
			return;
		}
		Instant now = Instant.now(clock);
		if (approval.getStatus() == HumanApprovalStatus.APPROVED) {
			String from = step.getStatus().name();
			RunExecutionState gateState = executionState(run);
			gateState.resetConsecutiveFailures();
			executionStateRepository.save(gateState);
			attempt.markSuccess(null, now);
			step.markSuccess(now);
			run.markRunning(now);
			auditService.stepEvent(EventType.STEP_RESUMED, run, step, attempt, from,
				step.getStatus().name());
			auditService.stepEvent(EventType.STEP_SUCCEEDED, run, step, attempt, from,
				step.getStatus().name());
			advance(run);
		}
		else if (approval.getStatus() == HumanApprovalStatus.REJECTED) {
			String message = "Human gate rejected"
				+ (approval.getReviewer() == null || approval.getReviewer().isBlank()
					? "" : " by " + approval.getReviewer());
			fail(run, step, attempt, message, null, null, false);
		}
	}

	/**
	 * Approves a paused HUMAN_GATE step. Repeated approval is idempotent;
	 * approving after a rejection conflicts and fails closed.
	 */
	public HumanApproval approveHumanGate(String runId, String stepId, String reviewer,
			String comment) {
		return decideHumanGate(runId, stepId, reviewer, comment, true);
	}

	/**
	 * Rejects a paused HUMAN_GATE step, terminating the step and the run.
	 * Repeated rejection is idempotent; rejecting after an approval conflicts.
	 */
	public HumanApproval rejectHumanGate(String runId, String stepId, String reviewer,
			String comment) {
		return decideHumanGate(runId, stepId, reviewer, comment, false);
	}

	private HumanApproval decideHumanGate(String runId, String stepId, String reviewer,
			String comment, boolean approve) {
		if (humanApprovalRepository == null) {
			throw new IllegalStateException("Human gate approval service unavailable");
		}
		PlanRun run = runRepository.get(runId);
		if (run == null) {
			throw new IllegalArgumentException("Plan run not found: " + runId);
		}
		StepRun step = run.getSteps().stream().filter(candidate -> candidate.getStepId()
			.equals(stepId)).findFirst().orElseThrow(
				() -> new IllegalArgumentException("Step not found: " + stepId));
		PlanStep definition = step(run.getPlan(), stepId);
		if (definition.executionType() != StepExecutionType.HUMAN_GATE) {
			throw new IllegalStateException("Step is not a HUMAN_GATE: " + stepId);
		}
		HumanApproval approval = humanApprovalRepository.get(humanGateApprovalId(run, step));
		if (approval == null) {
			throw new IllegalStateException("Human gate is not waiting for approval");
		}
		HumanApprovalStatus desired = approve ? HumanApprovalStatus.APPROVED
			: HumanApprovalStatus.REJECTED;
		if (approval.getStatus() == desired) {
			return approval;
		}
		if (approval.getStatus() != HumanApprovalStatus.PENDING) {
			throw new IllegalStateException("Human gate already decided: "
				+ approval.getStatus());
		}
		if (approve) {
			approval.approve(reviewer == null ? "" : reviewer, comment);
		}
		else {
			approval.reject(reviewer == null ? "" : reviewer, comment);
		}
		humanApprovalRepository.save(approval);
		return approval;
	}

	private String humanGateApprovalId(PlanRun run, StepRun step) {
		return "gate-" + run.getId() + ":" + step.getStepId();
	}

	private ExecutionRecord persistToolRecord(PlanRun run, PlanStep definition, StepRun step,
			StepAttempt attempt, ToolExecutionResult result, ExecutionBudget budget,
			String workingDirectory) {
		if (executionRecordRepository == null) {
			return null;
		}
		ExecutionRecord record = new ExecutionRecord();
		record.setId("tool-" + UUID.randomUUID());
		record.setExecutionId(record.getId());
		record.setTaskId(run.getOriginalTaskId());
		record.setAgentName(definition.assignment() == null ? null
			: definition.assignment().agentName());
		record.setExecutorName("deterministic");
		record.setOperation(definition.toolName() == null || definition.toolName().isBlank()
			? result.tool().name() : definition.toolName());
		record.setStatus(result.success() ? "SUCCESS" : "FAILED");
		record.setMessage(result.success() ? "Tool step succeeded" : "Tool step failed");
		record.setOutput(result.output());
		record.setExitCode(result.exitCode());
		record.setErrorCode(result.failureClass() == null ? null : result.failureClass().name());
		record.setErrorMessage(result.error());
		record.setPlanRunId(run.getId());
		record.setStepRunId(step.getId());
		record.setAttemptId(attempt.getId());
		// SELF-HOSTING-GATE-BLOCKER-01-FIX：记录 tool 实际 workingDirectory（模块级目录），
		// 而非 execution workspace root；UI/Diagnosis evidence 直接读取真实目录。
		record.setWorkspace(workingDirectory == null || workingDirectory.isBlank()
			? workspacePath(run) : workingDirectory);
		record.setExecutionType(definition.executionType().name());
		record.setValidationProfile(budget.validationProfile().name());
		Instant now = Instant.now(clock);
		record.setStartedAt(now.minusMillis(result.durationMs()));
		record.setCompletedAt(now);
		executionRecordRepository.save(record);
		return record;
	}

	private DeterministicTool deterministicTool(PlanStep definition) {
		String toolName = definition.toolName() == null || definition.toolName().isBlank()
			? "shell" : definition.toolName();
		return DeterministicTool.fromName(toolName).orElseThrow(() ->
			new IllegalStateException("Unsupported deterministic tool: " + toolName));
	}

	/**
	 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：把 TOOL_STEP 的 inputArtifacts 解析为
	 * inputKey → content 映射（复用 AI 步骤的 resolveInputs，含 ExecutionRecord
	 * fallback）。required artifact 缺失时 resolveInputs 抛异常 fail-closed。
	 */
	private Map<String, String> resolveToolInputs(PlanRun run, PlanStep definition) {
		if (definition.inputArtifacts().isEmpty()) {
			return Map.of();
		}
		Map<String, Object> resolved = resolveInputs(run, definition);
		Map<String, String> inputs = new java.util.LinkedHashMap<>();
		for (Map.Entry<String, Object> entry : resolved.entrySet()) {
			if (entry.getValue() instanceof Map<?, ?> value) {
				Object content = value.get("content");
				if (content != null) {
					inputs.put(entry.getKey(), String.valueOf(content));
				}
			}
		}
		return inputs;
	}

	private String stepWorkingDirectory(PlanStep definition, String workspacePath) {
		DeterministicTool tool = deterministicTool(definition);
		Object dir = stepMetadata(definition, "workingDirectory");
		if (dir instanceof String text && !text.isBlank()) {
			if (workspacePath == null || workspacePath.isBlank()
					|| withinWorkspace(text, workspacePath)) {
				// V1 Final Gate：MAVEN/NPM 的声明目录必须实际包含构建标记文件
				// （pom.xml / package.json）；否则解析到 workspace 内实际模块目录，
				// 防止 planner 声明 workspace 根目录导致 "no POM in this directory"。
				if (requiresBuildMarker(tool) && !hasBuildMarker(text, tool)) {
					return ToolWorkingDirectoryResolver.resolve(tool, workspacePath);
				}
				return text;
			}
			return workspacePath;
		}
		return ToolWorkingDirectoryResolver.resolve(tool, workspacePath);
	}

	/** 需要构建标记文件（pom.xml / package.json）才能确定实际模块目录的工具 */
	private static boolean requiresBuildMarker(DeterministicTool tool) {
		return tool == DeterministicTool.MAVEN || tool == DeterministicTool.NPM;
	}

	/** 声明目录本身是否已包含对应构建标记文件 */
	private static boolean hasBuildMarker(String directory, DeterministicTool tool) {
		String marker = switch (tool) {
			case MAVEN -> "pom.xml";
			case NPM -> "package.json";
			default -> null;
		};
		return marker != null && Files.isRegularFile(Path.of(directory).resolve(marker));
	}

	private static boolean withinWorkspace(String candidate, String workspacePath) {
		Path root = Path.of(workspacePath).toAbsolutePath().normalize();
		return Path.of(candidate).toAbsolutePath().normalize().startsWith(root);
	}

	private Duration stepTimeout(PlanStep definition) {
		Object seconds = stepMetadata(definition, "timeoutSeconds");
		if (seconds instanceof Number number && number.longValue() > 0) {
			return Duration.ofSeconds(number.longValue());
		}
		return null;
	}

	private Object stepMetadata(PlanStep definition, String key) {
		Object value = definition.parameters().get(key);
		if (value == null) {
			value = definition.toolArguments().get(key);
		}
		return value;
	}

	private List<String> arguments(PlanStep definition) {
		Object url = definition.toolArguments().get("url");
		if (url != null) {
			return List.of(String.valueOf(url));
		}
		Object args = definition.toolArguments().get("args");
		if (args instanceof List<?> list) {
			return list.stream().map(String::valueOf).toList();
		}
		Object command = definition.toolArguments().get("command");
		if (command instanceof String text && !text.isBlank()) {
			// V1 Final Gate: MAVEN test step —— 只跑 planner 显式提取的测试类（targeted test），
			// 绝不默认全量 mvn test；无法确定测试目标时 fail closed
			if ("maven".equals(definition.toolName()) && "test".equals(text)) {
				Object testClass = definition.toolArguments().get("testClass");
				if (testClass instanceof String target && !target.isBlank()) {
					return List.of("-Dtest=" + target, text);
				}
				throw new IllegalStateException(
					"MAVEN test step requires an explicit test class target; "
					+ "refusing to run the full test suite");
			}
			return List.of(text);
		}
		return List.of();
	}

	private Map<String, Object> plannerMetadata(PlanRun run) {
		if (run.getPlan() == null || run.getPlan().snapshot() == null) {
			return Map.of();
		}
		return run.getPlan().snapshot().plannerMetadata();
	}

	/**
	 * FIX-READ-WRITE-EXECUTION-WORKSPACE-PREPARATION-V1：
	 * READ_WRITE PlanRun 在调度任何 Step（STEP_ATTEMPT_STARTED）之前统一创建并确认
	 * 隔离 execution workspace（git worktree）。ensureReady() 幂等——已存在 READY
	 * worktree 时直接复用，保证 TOOL_STEP / AI_STEP / 验证步骤始终使用同一个
	 * worktree，且绝不回退 source workspace。创建失败 fail-closed：抛异常由
	 * advance() 捕获并将 PlanRun 标记 FAILED。READ_ONLY run 不触发任何准备。
	 */
	private void prepareExecutionWorkspace(PlanRun run) {
		if (executionWorkspaceService == null) {
			return;
		}
		Object mode = plannerMetadata(run).get("executionMode");
		if (!"READ_WRITE".equals(mode)) {
			return;
		}
		String taskId = run.getOriginalTaskId();
		if (taskId == null || taskId.isBlank()) {
			throw new IllegalStateException(
				"READ_WRITE plan run has no original task id: " + run.getId());
		}
		ExecutionContext context = new ExecutionContext();
		context.setTaskId(taskId);
		context.setProjectId(metadataString(run, "projectId"));
		context.setJobId(run.getId());
		context.setParameters(Map.of("executionMode", "READ_WRITE"));
		context.getMetadata().putAll(plannerMetadata(run));
		executionWorkspaceService.ensureReady(context);
	}

	private String workspacePath(PlanRun run) {
		// V1 Final Gate 续修：TOOL_STEP/SYSTEM_STEP 的 workspace 根优先解析为
		// 当前 Task 的 Execution Workspace（worktree），而非 plannerMetadata 的 Source Workspace。
		String taskId = run.getOriginalTaskId();
		Object mode = plannerMetadata(run).get("executionMode");
		boolean readWrite = "READ_WRITE".equals(mode);
		if (readWrite && taskId != null) {
			if (executionWorkspaceService == null) {
				throw new IllegalStateException(
					"Execution workspace service unavailable for READ_WRITE task " + taskId);
			}
			ExecutionWorkspace workspace = executionWorkspaceService.findByTaskId(taskId);
			if (workspace == null || workspace.getExecutionWorkspace() == null
					|| workspace.getExecutionWorkspace().isBlank()) {
				throw new IllegalStateException(
					"Execution workspace required for READ_WRITE task " + taskId
						+ " but not found; refusing to fall back to source workspace");
			}
			return workspace.getExecutionWorkspace();
		}
		// READ_ONLY / legacy：有 Execution Workspace 则优先使用，否则回退 plannerMetadata.workspacePath
		if (taskId != null && executionWorkspaceService != null) {
			ExecutionWorkspace workspace = executionWorkspaceService.findByTaskId(taskId);
			if (workspace != null && workspace.getExecutionWorkspace() != null
					&& !workspace.getExecutionWorkspace().isBlank()) {
				return workspace.getExecutionWorkspace();
			}
		}
		Object path = plannerMetadata(run).get("workspacePath");
		return path == null ? null : String.valueOf(path);
	}

	private String toolFailureMessage(ToolExecutionResult result) {
		String error = result.error();
		if (error == null || error.isBlank()) {
			return "Tool step failed: " + result.tool() + " (exit " + result.exitCode() + ")";
		}
		return "Tool step failed: " + result.tool() + " (exit " + result.exitCode()
			+ "): " + error;
	}

	/**
	 * Recreates the job binding for an attempt that was started but whose job
	 * submission never completed (crash window) or whose job row is missing.
	 * The deterministic job id makes the submission idempotent: a job created
	 * before the crash is reused instead of duplicated.
	 */
	private void repairMissingJob(PlanRun run, StepRun step, StepAttempt attempt) {
		PlanStep definition = step(run.getPlan(), step.getStepId());
		RunExecutionState state = executionState(run);
		ExecutionLimits limits = ExecutionLimits.resolve(plannerMetadata(run));
		state.incrementRepairAttempts();
		state.recordFailure(FailureClass.EXECUTOR_FAILED, FailureSeverity.L1_AI_RECOVERABLE,
			FailureResponse.RETRY_AI, attempt == null ? 0 : attempt.getNumber(),
			limits.maxRepairAttempts(), "Submitted job missing; repairing job binding");
		executionStateRepository.save(state);
		if (limits.exceeded(state) != null
				|| state.getRepairAttempts() >= limits.maxRepairAttempts()) {
			stopForLimit(run, step, attempt, "maxRepairAttempts",
				FailureClass.EXECUTOR_FAILED, state);
			return;
		}
		auditService.guardrailEvent(EventType.AI_REPAIR_REQUESTED, run, step, attempt,
			step.getStatus().name(), step.getStatus().name(),
			"AI repair requested " + state.getRepairAttempts() + "/"
				+ limits.maxRepairAttempts(),
			failureMetadata(state));
		try {
			TaskDefinition task = taskFactory.create(run, definition, step, attempt,
				resolveInputs(run, definition));
			String submitJobId = attempt.getJobId() == null
				? jobId(attempt.getId()) : attempt.getJobId();
			JobSubmissionResponse submission = jobService.submit(task, submitJobId);
			attempt.bindJob(submission.jobId());
			auditService.stepEvent(EventType.STEP_JOB_BOUND, run, step, attempt,
				attempt.getStatus().name(), attempt.getStatus().name());
		}
		catch (RuntimeException exception) {
			fail(run, step, attempt, errorMessage(exception), null, null, false);
		}
	}

	/**
	 * Closes the create-run / consume-approval crash window: when a run exists
	 * for an approval that is still APPROVED, the approval is consumed
	 * atomically by the recovery reconcile.
	 */
	private void consumeApprovalIfPending(PlanRun run) {
		PlanApprovalRequest approval = approvalService.get(run.getApprovalId());
		if (approval != null && approval.getStatus() == ApprovalStatus.APPROVED) {
			approvalService.consume(run.getApprovalId());
		}
	}

	private static String runId(String approvalId) {
		return "run-" + approvalId;
	}

	private static String stepRunId(String runId, String stepId) {
		return runId + ":step:" + stepId;
	}

	private static String attemptId(String runId, String stepId, int attemptNumber) {
		return runId + ":step:" + stepId + ":attempt:" + attemptNumber;
	}

	private static String jobId(String attemptId) {
		return "job-" + attemptId;
	}

	private Map<String, Object> resolveInputs(PlanRun run, PlanStep step) {
		Map<String, Object> inputs = new java.util.LinkedHashMap<>();
		for (ArtifactReference reference : step.inputArtifacts()) {
			StepRun sourceRun = stepRun(run, reference.fromStepId());
			StepAttempt sourceAttempt = sourceRun.getCurrentAttempt();
			ExecutionJob sourceJob = sourceAttempt == null ? null
				: jobService.get(sourceAttempt.getJobId());
			ExecutionArtifact artifact = sourceJob == null || sourceJob.getResult() == null
				? null : sourceJob.getResult().getArtifacts().stream()
					.filter(item -> reference.artifactType().equals(item.getType()))
					.filter(item -> reference.artifactName() == null
						|| reference.artifactName().isBlank()
						|| reference.artifactName().equals(item.getName()))
					.findFirst().orElse(null);
			// TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：TOOL_STEP 走 deterministic 执行器且
			// 不创建 ExecutionJob（sourceJob=null）→ 最小 handoff：fallback 查
			// ExecutionRecord（taskId+stepRunId）取其 output 作为 artifact content。
			if (artifact == null && executionRecordRepository != null) {
				artifact = executionRecordRepository.getAll().stream()
					.filter(record -> run.getOriginalTaskId().equals(record.getTaskId()))
					.filter(record -> sourceRun.getId().equals(record.getStepRunId()))
					.filter(record -> record.getOutput() != null && !record.getOutput().isBlank())
					.findFirst()
					.map(record -> {
						ExecutionArtifact fallback = new ExecutionArtifact();
						fallback.setType(reference.artifactType());
						fallback.setName(reference.artifactName());
						fallback.setMediaType("text/plain");
						fallback.setContent(record.getOutput());
						return fallback;
					})
					.orElse(null);
			}
			if (artifact == null) {
				if (reference.required()) {
					throw new IllegalStateException("Required input artifact is unavailable: "
						+ reference.inputKey());
				}
				continue;
			}
			Map<String, Object> value = new java.util.LinkedHashMap<>();
			value.put("fromStepId", reference.fromStepId());
			value.put("executionRecordId", sourceJob == null ? null
				: sourceJob.getExecutionRecordId());
			value.put("type", artifact.getType());
			value.put("name", artifact.getName());
			value.put("mediaType", artifact.getMediaType());
			value.put("uri", artifact.getUri());
			value.put("content", artifact.getContent());
			inputs.put(reference.inputKey(), value);
		}
		return inputs;
	}

	private boolean dependenciesSucceeded(PlanRun run, String stepId) {
		return run.getPlan().dependencies().stream()
			.filter(dependency -> dependency.toStepId().equals(stepId))
			.map(Dependency::fromStepId)
			.allMatch(source -> stepRun(run, source).getStatus() == StepRunStatus.SUCCESS);
	}

	private boolean resultSatisfies(PlanRun run, StepRun stepRun, ExecutionResult result) {
		if (result == null || !result.isSuccess()) {
			return false;
		}
		PlanStep step = step(run.getPlan(), stepRun.getStepId());
		if (!artifactsSatisfy(step, result)) return false;
		return !step.requiresWorkspaceChange() || hasWorkspaceChange(result);
	}

	private boolean artifactsSatisfy(PlanStep step, ExecutionResult result) {
		for (ExpectedArtifact expected : step.expectedArtifacts()) {
			long count = result.getArtifacts().stream()
				.filter(artifact -> matches(artifact, expected))
				.count();
			if (count < expected.minimumCount()) {
				return false;
			}
		}
		return true;
	}

	private boolean hasWorkspaceChange(ExecutionResult result) {
		return result.getArtifacts().stream().anyMatch(artifact -> {
			if ("git-diff".equals(artifact.getType())
					&& "changes.patch".equals(artifact.getName())) {
				return artifact.getContent() != null && !artifact.getContent().isBlank();
			}
			if ("git-untracked-files".equals(artifact.getType())) {
				Object count = artifact.getMetadata().get("count");
				return count instanceof Number number && number.longValue() > 0;
			}
			return "git-untracked-file".equals(artifact.getType());
		});
	}

	private String artifactFailureMessage(PlanRun run, StepRun step, ExecutionResult result) {
		PlanStep definition = step(run.getPlan(), step.getStepId());
		if (result != null && artifactsSatisfy(definition, result)
				&& definition.requiresWorkspaceChange() && !hasWorkspaceChange(result)) {
			return "EXPECTED_WORKSPACE_CHANGE_NOT_FOUND: required workspace change was not produced";
		}
		return "Expected artifact requirements were not satisfied";
	}

	private boolean matches(ExecutionArtifact artifact, ExpectedArtifact expected) {
		return same(expected.type(), artifact.getType())
			&& optionalSame(expected.name(), artifact.getName())
			&& optionalSame(expected.mediaType(), artifact.getMediaType());
	}

	private boolean same(String expected, String actual) {
		return expected != null && expected.equals(actual);
	}

	private boolean optionalSame(String expected, String actual) {
		return expected == null || expected.isBlank() || expected.equals(actual);
	}

	private void fail(PlanRun run, StepRun step, StepAttempt attempt, String error,
			String recordId, ExecutionJob job, boolean artifactMissing) {
		String message = error == null || error.isBlank() ? "Step execution failed" : error;
		Instant now = Instant.now(clock);
		PlanStep definition = step(run.getPlan(), step.getStepId());
		RunExecutionState state = executionState(run);
		FailureClass failureClass = FailureClassifier.classifyMessage(message);
		FailureSeverity severity = FailureClassifier.severity(failureClass);
		FailureResponse response = FailureClassifier.response(failureClass);
		ExecutionLimits limits = ExecutionLimits.resolve(plannerMetadata(run));
		// An L1 failure of an AI job may be repaired by a bounded AI repair
		// job unless the step explicitly requests a replan or the failure is a
		// contract/artifact mismatch. Tool failures and human decisions never
		// auto-repair.
		boolean aiRepairable = job != null && !artifactMissing
			&& severity == FailureSeverity.L1_AI_RECOVERABLE
			&& (response == FailureResponse.RETRY_AI || response == FailureResponse.REPLAN_AI)
			&& definition.failurePolicy() != FailurePolicy.REQUEST_REPLAN;
		state.incrementConsecutiveFailures();
		if (aiRepairable) {
			state.incrementRepairAttempts();
		}
		state.recordFailure(failureClass, severity, response,
			attempt == null ? 0 : attempt.getNumber(), maxAttempts(limits, response), message);
		state.setRecommendedAction(
			FailureClassifier.recommendedAction(failureClass, response).name());
		executionStateRepository.save(state);
		if (aiRepairable) {
			if (state.getRepairAttempts() >= limits.maxRepairAttempts()) {
				repairExhausted(run, step, attempt, state,
					"AI repair attempts exhausted (" + state.getRepairAttempts() + "/"
						+ limits.maxRepairAttempts() + "): " + message);
				return;
			}
			if (submitAiRepair(run, definition, step, attempt, message, state, limits)) {
				attempt.markRunning();
				step.markRunning();
				return;
			}
		}
		if (attempt != null) {
			attempt.markFailed(recordId, message, now);
		}
		step.markFailed(message, now);
		auditService.stepEvent(EventType.STEP_FAILED, run, step, attempt, "RUNNING",
			step.getStatus().name());
		if (severity == FailureSeverity.L4_SYSTEM_FAILURE) {
			escalate(run, step, attempt, failureClass, severity, response, state,
				"System execution stopped: " + message);
			return;
		}
		if (severity == FailureSeverity.L2_HUMAN_DECISION
				|| severity == FailureSeverity.L3_HUMAN_REQUIRED) {
			escalate(run, step, attempt, failureClass, severity, response, state, message);
			return;
		}
		String exceeded = limits.exceeded(state);
		if (exceeded != null) {
			stopForLimit(run, step, attempt, exceeded, failureClass, state);
			return;
		}
		if (severity == FailureSeverity.L0_RECOVERABLE) {
			// Deterministic retry is exhausted; escalate instead of looping.
			escalate(run, step, attempt, failureClass, severity, response, state,
				"Recoverable retry exhausted: " + message);
			return;
		}
		if (definition.failurePolicy() == FailurePolicy.REQUEST_REPLAN) {
			state.incrementReplanAttempts();
			state.setRecommendedAction(RecommendedAction.REPLAN.name());
			executionStateRepository.save(state);
			if (limits.exceeded(state) != null
					|| state.getReplanAttempts() >= limits.maxReplanAttempts()) {
				stopForLimit(run, step, attempt, "maxReplanAttempts", failureClass, state);
				return;
			}
			replanRequestService.create(run, step, job, message, artifactMissing);
			run.markReplanRequired(message, now);
		}
		else {
			run.markFailed(message, now);
		}
	}

	/**
	 * Submits one bounded AI repair job for an L1 AI failure and binds it to
	 * the running attempt with a deterministic repair job id so reconcile
	 * ticks never create a duplicate. Returns false when a limit is already
	 * reached or submission fails; the caller then falls through to the
	 * normal failure path.
	 */
	private boolean submitAiRepair(PlanRun run, PlanStep definition, StepRun step,
			StepAttempt attempt, String failureMessage, RunExecutionState state,
			ExecutionLimits limits) {
		if (limits.exceeded(state) != null) {
			return false;
		}
		try {
			TaskDefinition task = taskFactory.create(run, definition, step, attempt,
				resolveInputs(run, definition));
			task.setId(task.getId() + ":repair:" + state.getRepairAttempts());
			Map<String, Object> metadata = new java.util.LinkedHashMap<>(task.getMetadata());
			metadata.put("isRepair", true);
			metadata.put("repairAttempt", state.getRepairAttempts());
			metadata.put("repairReason", failureMessage);
			task.setMetadata(Map.copyOf(metadata));
			String repairJobId = "job-" + attempt.getId() + ":repair:"
				+ state.getRepairAttempts();
			JobSubmissionResponse submission = jobService.submit(task, repairJobId);
			attempt.bindJob(submission.jobId());
			state.incrementAiAttempts();
			state.incrementTotalAttempts();
			executionStateRepository.save(state);
			auditService.guardrailEvent(EventType.AI_REPAIR_REQUESTED, run, step, attempt,
				step.getStatus().name(), "REPAIR",
				"AI repair requested " + state.getRepairAttempts() + "/"
					+ limits.maxRepairAttempts(),
				failureMetadata(state));
			return true;
		}
		catch (RuntimeException exception) {
			return false;
		}
	}

	/**
	 * Marks the run as needing intervention with the severity-appropriate
	 * intervention status and audit event. The run never stays in an
	 * automatic retry loop at this severity.
	 */
	private void escalate(PlanRun run, StepRun step, StepAttempt attempt,
			FailureClass failureClass, FailureSeverity severity, FailureResponse response,
			RunExecutionState state, String reason) {
		switch (severity) {
			case L4_SYSTEM_FAILURE -> {
				state.setInterventionStatus(InterventionStatus.STOPPED_SYSTEM_FAILURE.name());
				auditService.guardrailEvent(EventType.SYSTEM_EXECUTION_STOPPED, run, step,
					attempt, run.getStatus().name(),
					PlanRunStatus.NEEDS_INTERVENTION.name(), reason, failureMetadata(state));
			}
			case L3_HUMAN_REQUIRED -> {
				state.setInterventionStatus(InterventionStatus.HUMAN_REQUIRED.name());
				auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REQUIRED, run, step,
					attempt, run.getStatus().name(),
					PlanRunStatus.NEEDS_INTERVENTION.name(), reason, failureMetadata(state));
			}
			case L2_HUMAN_DECISION -> {
				state.setInterventionStatus(InterventionStatus.HUMAN_GATE.name());
				auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REQUIRED, run, step,
					attempt, run.getStatus().name(),
					PlanRunStatus.NEEDS_INTERVENTION.name(), reason, failureMetadata(state));
			}
			default -> {
				state.setInterventionStatus(
					InterventionStatus.HUMAN_INTERVENTION_REQUIRED.name());
				auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REQUIRED, run, step,
					attempt, run.getStatus().name(),
					PlanRunStatus.NEEDS_INTERVENTION.name(), reason, failureMetadata(state));
			}
		}
		executionStateRepository.save(state);
		run.markNeedsIntervention(reason, Instant.now(clock));
	}

	/**
	 * Stops the run when an execution limit is reached. No new job, LLM call
	 * or tool execution is started after this point.
	 */
	private void stopForLimit(PlanRun run, StepRun step, StepAttempt attempt, String exceeded,
			FailureClass failureClass, RunExecutionState state) {
		String reason = "Execution limit reached: " + exceeded;
		auditService.guardrailEvent(EventType.EXECUTION_LIMIT_REACHED, run, step, attempt,
			run.getStatus().name(), PlanRunStatus.NEEDS_INTERVENTION.name(), reason,
			failureMetadata(state));
		auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REQUIRED, run, step, attempt,
			run.getStatus().name(), PlanRunStatus.NEEDS_INTERVENTION.name(), reason,
			failureMetadata(state));
		state.setInterventionStatus(InterventionStatus.LIMIT_REACHED.name());
		executionStateRepository.save(state);
		run.markNeedsIntervention(reason, Instant.now(clock));
	}

	/**
	 * Marks the run for human intervention after the AI repair budget is
	 * exhausted.
	 */
	private void repairExhausted(PlanRun run, StepRun step, StepAttempt attempt,
			RunExecutionState state, String reason) {
		auditService.guardrailEvent(EventType.AI_REPAIR_EXHAUSTED, run, step, attempt,
			run.getStatus().name(), PlanRunStatus.NEEDS_INTERVENTION.name(), reason,
			failureMetadata(state));
		auditService.guardrailEvent(EventType.HUMAN_INTERVENTION_REQUIRED, run, step, attempt,
			run.getStatus().name(), PlanRunStatus.NEEDS_INTERVENTION.name(), reason,
			failureMetadata(state));
		state.setInterventionStatus(InterventionStatus.HUMAN_INTERVENTION_REQUIRED.name());
		executionStateRepository.save(state);
		run.markNeedsIntervention(reason, Instant.now(clock));
	}

	private int maxAttempts(ExecutionLimits limits, FailureResponse response) {
		return switch (response) {
			case RETRY_TOOL -> limits.maxToolAttempts();
			case RETRY_AI, REPLAN_AI -> limits.maxRepairAttempts();
			case REQUEST_HUMAN, STOP -> 0;
		};
	}

	private Map<String, Object> failureMetadata(RunExecutionState state) {
		Map<String, Object> metadata = new java.util.LinkedHashMap<>();
		metadata.put("failureClass", state.getLastFailureClass() == null
			? "" : state.getLastFailureClass());
		metadata.put("severity", state.getLastSeverity() == null ? "" : state.getLastSeverity());
		metadata.put("response", state.getLastResponse() == null ? "" : state.getLastResponse());
		metadata.put("attempt", state.getLastAttempt());
		metadata.put("maxAttempts", state.getLastMaxAttempts());
		metadata.put("reason", state.getLastReason() == null ? "" : state.getLastReason());
		metadata.put("recommendedAction", state.getRecommendedAction() == null
			? "" : state.getRecommendedAction());
		return metadata;
	}

	private RunExecutionState executionState(PlanRun run) {
		if (executionStateRepository == null) {
			throw new IllegalStateException("Execution guardrail service unavailable");
		}
		RunExecutionState state = executionStateRepository.get(run.getId());
		if (state == null) {
			state = new RunExecutionState(run.getId());
			executionStateRepository.save(state);
		}
		return state;
	}

	private String exceededLimit(PlanRun run) {
		return ExecutionLimits.resolve(plannerMetadata(run)).exceeded(executionState(run));
	}

	private StepRun activeStep(PlanRun run) {
		return run.getSteps().stream()
			.filter(step -> step.getStatus() == StepRunStatus.RUNNING
				|| step.getStatus() == StepRunStatus.WAITING_APPROVAL)
			.findFirst().orElse(null);
	}

	private StepRun stepRun(PlanRun run, String stepId) {
		return run.getSteps().stream().filter(step -> step.getStepId().equals(stepId))
			.findFirst().orElseThrow();
	}

	private PlanStep step(Plan plan, String stepId) {
		return plan.steps().stream().filter(step -> step.id().equals(stepId))
			.findFirst().orElseThrow();
	}

	private boolean terminal(PlanRunStatus status) {
		return status == PlanRunStatus.SUCCESS || status == PlanRunStatus.FAILED
			|| status == PlanRunStatus.REPLAN_REQUIRED
			|| status == PlanRunStatus.NEEDS_INTERVENTION
			|| status == PlanRunStatus.ABORTED;
	}

	private String errorMessage(RuntimeException exception) {
		return exception.getMessage() == null || exception.getMessage().isBlank()
			? exception.getClass().getSimpleName() : exception.getMessage();
	}

	@PreDestroy
	void stopMonitor() {
		monitor.shutdownNow();
	}
}

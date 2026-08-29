package com.aidevos.orchestrator.execution;

import com.aidevos.orchestrator.agent.AgentResolutionException;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.agent.AgentResolver;
import com.aidevos.orchestrator.agent.ResolvedAgent;
import com.aidevos.orchestrator.executor.AgentExecutor;
import com.aidevos.orchestrator.execution.tool.ToolExecutionRequest;
import com.aidevos.orchestrator.execution.tool.ToolExecutionResult;
import com.aidevos.orchestrator.execution.tool.ToolExecutionService;
import com.aidevos.orchestrator.modelregistry.ModelResolutionException;
import com.aidevos.orchestrator.operation.DeterministicOperationExecutor;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspace;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspaceService;
import com.aidevos.orchestrator.job.JobLease;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.model.ExecutionRecord;
import com.aidevos.orchestrator.model.TaskDefinition;
import com.aidevos.orchestrator.executionroute.ExecutionRouteResolver;
import com.aidevos.orchestrator.modelregistry.ModelExecutionContext;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class ExecutionEngine {

	private static final String EXECUTOR_FAILURE = "EXECUTOR_FAILURE";
	private static final String AGENT_RESOLUTION_FAILURE = "AGENT_RESOLUTION_FAILURE";

	private final AgentResolver agentResolver;
	private final ExecutionRecordManager executionRecordManager;
	private final AuditService auditService;
	private final ExecutionAttemptRepository attemptRepository;
	private final DeterministicOperationExecutor deterministicExecutor;
	private final ExecutionWorkspaceService executionWorkspaceService;
	private final ExecutionRouteResolver routeResolver;
	private volatile ToolExecutionService toolExecutionService;
	private volatile com.aidevos.orchestrator.recovery.RecoveryCoordinator recoveryCoordinator;
	private volatile ExecutionRouteResolver routeResolverOverride;

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager) {
		this(agentResolver, executionRecordManager, AuditService.noop(), new InMemoryExecutionAttemptRepository(), null, null);
	}

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			AuditService auditService) {
		this(agentResolver, executionRecordManager, auditService,
			new InMemoryExecutionAttemptRepository(), null, null);
	}

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			ExecutionAttemptRepository attemptRepository) {
		this(agentResolver, executionRecordManager, AuditService.noop(), attemptRepository, null, null);
	}

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			AuditService auditService, ExecutionAttemptRepository attemptRepository) {
		this(agentResolver, executionRecordManager, auditService, attemptRepository, null);
	}

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			AuditService auditService, ExecutionAttemptRepository attemptRepository,
			DeterministicOperationExecutor deterministicExecutor) {
		this(agentResolver, executionRecordManager, auditService, attemptRepository, deterministicExecutor, null);
	}

	@Autowired
	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			AuditService auditService, ExecutionAttemptRepository attemptRepository,
			DeterministicOperationExecutor deterministicExecutor, ExecutionWorkspaceService executionWorkspaceService) {
		this(agentResolver, executionRecordManager, auditService, attemptRepository, deterministicExecutor, executionWorkspaceService, null);
	}

	public ExecutionEngine(AgentResolver agentResolver, ExecutionRecordManager executionRecordManager,
			AuditService auditService, ExecutionAttemptRepository attemptRepository,
			DeterministicOperationExecutor deterministicExecutor, ExecutionWorkspaceService executionWorkspaceService,
			ExecutionRouteResolver routeResolver) {
		this.agentResolver = agentResolver;
		this.executionRecordManager = executionRecordManager;
		this.auditService = auditService;
		this.attemptRepository = attemptRepository;
		this.deterministicExecutor = deterministicExecutor;
		this.executionWorkspaceService = executionWorkspaceService;
		this.routeResolver = routeResolver;
	}

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	public void setRecoveryCoordinator(com.aidevos.orchestrator.recovery.RecoveryCoordinator value) {
		this.recoveryCoordinator = value;
	}

	@Autowired(required = false)
	public void setToolExecutionService(ToolExecutionService service) {
		this.toolExecutionService = service;
	}

	@Autowired(required = false)
	public void setExecutionRouteResolver(ExecutionRouteResolver resolver) { this.routeResolverOverride = resolver; }

	public ExecutionResult execute(TaskDefinition taskDefinition) {
		return execute(taskDefinition, null, null);
	}

	public ExecutionResult execute(TaskDefinition taskDefinition, String jobId) {
		return execute(taskDefinition, jobId, null);
	}

	public ExecutionResult execute(TaskDefinition taskDefinition, String jobId, JobLease lease) {
		Instant startedAt = Instant.now();
		String executionId = UUID.randomUUID().toString();
		String agentName = taskDefinition.getAgentName();
		String executorName = null;
		ExecutionContext context = null;
		ExecutionAttempt attempt = startAttempt(taskDefinition, jobId, executionId, startedAt, lease);
		auditService.executionFlow("EXECUTION_ATTEMPT_CREATED", taskMetadataString(taskDefinition, "originalTaskId"),
			taskMetadataString(taskDefinition, "planRunId"), taskMetadataString(taskDefinition, "stepRunId"),
			jobId, taskMetadataString(taskDefinition, "approvalId"), attempt.getId(), null,
			taskDefinition.getAgentName(), null, null, "STARTING", "attempt created", null);
		if (taskDefinition.getOperation() != null) {
			attemptRepository.save(attempt);
			return executeDeterministic(taskDefinition, jobId, executionId, startedAt, attempt);
		}
		ExecutionResult result;
		try {
			String executionType = taskMetadataString(taskDefinition, "executionType");
			if (StepExecutionType.TOOL_STEP.name().equals(executionType)
					|| StepExecutionType.SYSTEM_STEP.name().equals(executionType)) {
				throw new DeterministicStepRoutingException(executionType);
			}
			ResolvedAgent resolvedAgent = agentResolver.resolve(taskDefinition);
			Map<String,Object> routeSnapshot = Map.of();
			if (resolvedAgent.definition().isRequiresExecutionRoute()) {
				ExecutionRouteResolver resolver = routeResolver != null ? routeResolver : routeResolverOverride;
				if (resolver == null) throw new IllegalStateException("EXECUTION_ROUTE_RESOLVER_REQUIRED");
				routeSnapshot = resolver.resolve(taskDefinition);
				if (routeSnapshot == null || routeSnapshot.isEmpty()) throw new IllegalStateException("EXECUTION_ROUTE_SNAPSHOT_REQUIRED");
				Object routeAgent = routeSnapshot.get("agentId");
				resolvedAgent = agentResolver.resolveById(routeAgent == null ? null : String.valueOf(routeAgent), taskDefinition);
				if (!resolvedAgent.definition().getName().equals(String.valueOf(routeAgent))) throw new IllegalStateException("EXECUTION_ROUTE_AGENT_MISMATCH");
			}
			agentName = resolvedAgent.definition().getName();
			auditService.agentEvent(EventType.AGENT_SELECTED, taskDefinition, executionId, jobId,
				agentName, "SELECTED");
			AgentExecutor executor = resolvedAgent.executor();
			executorName = executor.getType();
			auditService.executionFlow("EXECUTOR_RESOLVED", taskMetadataString(taskDefinition, "originalTaskId"),
				taskMetadataString(taskDefinition, "planRunId"), taskMetadataString(taskDefinition, "stepRunId"),
				jobId, taskMetadataString(taskDefinition, "approvalId"), attempt.getId(), executionId,
				agentName, executorName, null, null, "agent resolved", null);
				context = createContext(taskDefinition, resolvedAgent.definition(), jobId, executionId);
			if (resolvedAgent.definition().isRequiresExecutionRoute()) {
				context.setRouteSnapshot(routeSnapshot);
				context.setModelExecutionContext(ModelExecutionContext.fromSnapshot(routeSnapshot));
				attempt.freezeRouteSnapshot(context.getRouteSnapshot());
			}
			attemptRepository.save(attempt);
			prepareWorkspace(taskDefinition, context);
			auditService.agentEvent(EventType.AGENT_EXECUTION_STARTED, taskDefinition,
				context.getExecutionId(), jobId, agentName, "RUNNING");
			auditService.executionFlow("EXECUTOR_STARTED", context.getTaskId(),
				taskMetadataString(taskDefinition, "planRunId"), taskMetadataString(taskDefinition, "stepRunId"),
				jobId, taskMetadataString(taskDefinition, "approvalId"), attempt.getId(), executionId,
				agentName, executorName, null, "RUNNING", "executor started", null);
			auditService.executionEvent(EventType.EXECUTION_STARTED, taskDefinition,
				context.getExecutionId(), jobId, null, "RUNNING", agentName);
			try {
				result = executor.execute(context);
				finishAttempt(attempt, result);
				auditService.agentEvent(result.isSuccess() ? EventType.AGENT_EXECUTION_COMPLETED
					: EventType.AGENT_EXECUTION_FAILED, taskDefinition, context.getExecutionId(),
					jobId, agentName, result.isSuccess() ? "COMPLETED" : "FAILED");
				auditService.executionFlow("EXECUTOR_FINISHED", context.getTaskId(),
					taskMetadataString(taskDefinition, "planRunId"), taskMetadataString(taskDefinition, "stepRunId"),
					jobId, result.getApprovalId(), attempt.getId(), executionId, agentName, executorName,
					"RUNNING", result.isSuccess() ? "SUCCESS" : "FAILED", result.getMessage(), null);
			}
			catch (Exception exception) {
				result = failedResult(executorFailureMessage(executor, exception));
				applyModelResolutionFailure(result, exception);
				// FAILURE-DIAGNOSTICS-V1：保留原始异常类型与堆栈摘要（report 列持久化 + 诊断展示）。
				result.getMetadata().put("exceptionType", exception.getClass().getName());
				result.getMetadata().put("stackTrace", stackTraceOf(exception));
				failAttempt(attempt, EXECUTOR_FAILURE);
				auditService.executionFlow("EXECUTOR_FINISHED", context.getTaskId(),
					taskMetadataString(taskDefinition, "planRunId"), taskMetadataString(taskDefinition, "stepRunId"),
					jobId, contextMetadataString(context, "approvalId"), attempt.getId(), executionId,
					agentName, executorName, "RUNNING", "FAILED", result.getMessage(), EXECUTOR_FAILURE);
				auditService.agentEvent(EventType.AGENT_EXECUTION_FAILED, taskDefinition,
					context.getExecutionId(), jobId, agentName, "FAILED");
			}
		}
		catch (AgentResolutionException exception) {
			result = failedResult(exception.getMessage());
			result.getMetadata().put("exceptionType", exception.getClass().getName());
			result.getMetadata().put("stackTrace", stackTraceOf(exception));
			failAttempt(attempt, AGENT_RESOLUTION_FAILURE);
		}
		catch (DeterministicStepRoutingException exception) {
			result = failedResult(exception.getMessage());
			result.getMetadata().put("errorCode", "DETERMINISTIC_STEP_ROUTING_VIOLATION");
			result.getMetadata().put("exceptionType", exception.getClass().getName());
			result.getMetadata().put("stackTrace", stackTraceOf(exception));
			failAttempt(attempt, EXECUTOR_FAILURE);
		}

		ExecutionReport report = createReport(taskDefinition, agentName, result);
		ExecutionRecord record = createRecord(taskDefinition, agentName, executorName, result, report,
			context, startedAt, attempt);
		executionRecordManager.save(record);
		markWorkspaceResult(taskDefinition, jobId, result);
		EventType completedType = result.isApprovalRequired() ? EventType.EXECUTION_WAITING_APPROVAL
			: result.isSuccess() ? EventType.EXECUTION_COMPLETED : EventType.EXECUTION_FAILED;
		auditService.executionEvent(completedType, taskDefinition, record.getExecutionId(), jobId,
			record.getId(), record.getStatus(), agentName);
		// RECOVERY-AUTO-TRIGGER-CLOSEOUT：Execution 结构化 FAILED 落点（失败已持久化后）
		if (!result.isSuccess() && !result.isApprovalRequired() && recoveryCoordinator != null) {
			String originalTaskId = taskMetadataString(taskDefinition, "originalTaskId");
			if (originalTaskId != null && !originalTaskId.isBlank()) {
				recoveryCoordinator.onFailure(originalTaskId);
			}
		}
		return result;
	}

	/**
	 * Raised when work classified as a deterministic step (TOOL_STEP /
	 * SYSTEM_STEP) reaches the legacy agent executor. Such work must never be
	 * re-routed to an LLM; the engine fails it closed instead.
	 */
	private static final class DeterministicStepRoutingException extends RuntimeException {

		private DeterministicStepRoutingException(String executionType) {
			super("Deterministic step type " + executionType
				+ " must not run through the agent executor");
		}
	}

	private ExecutionResult executeDeterministic(TaskDefinition taskDefinition, String jobId,
			String executionId, Instant startedAt, ExecutionAttempt attempt) {
		ExecutionContext context = operationContext(taskDefinition, jobId, executionId);
		prepareWorkspace(taskDefinition, context);
		String operation = taskDefinition.getOperation().operation();
		auditService.executionFlow("OPERATION_ROUTED", context.getTaskId(), taskMetadataString(taskDefinition, "planRunId"),
			taskMetadataString(taskDefinition, "stepRunId"), jobId, null, attempt.getId(), executionId,
			"deterministic", "deterministic", null, "DETERMINISTIC", operation + " route=DETERMINISTIC", null, null, operation);
		auditService.executionFlow("DETERMINISTIC_EXECUTOR_STARTED", context.getTaskId(), taskMetadataString(taskDefinition, "planRunId"),
			taskMetadataString(taskDefinition, "stepRunId"), jobId, null, attempt.getId(), executionId,
			"deterministic", "deterministic", null, "RUNNING", operation, null, null, operation);
		ExecutionResult result;
		try {
			result = deterministicExecutor.execute(taskDefinition.getOperation(), context);
		}
		catch (RuntimeException exception) {
			result = failedResult(exception.getMessage());
			result.getMetadata().put("errorCode", "DETERMINISTIC_OPERATION_FAILED");
		}
		finishAttempt(attempt, result);
		auditService.executionFlow("DETERMINISTIC_EXECUTOR_FINISHED", context.getTaskId(), taskMetadataString(taskDefinition, "planRunId"),
			taskMetadataString(taskDefinition, "stepRunId"), jobId, null, attempt.getId(), executionId,
			"deterministic", "deterministic", "RUNNING", result.isSuccess() ? "SUCCESS" : "FAILED",
			operation, result.getMetadata().get("errorCode") == null ? null : String.valueOf(result.getMetadata().get("errorCode")), null, operation);
		ExecutionReport report = createReport(taskDefinition, "deterministic", result);
		ExecutionRecord record = createRecord(taskDefinition, "deterministic", "deterministic", result,
			report, context, startedAt, attempt);
		executionRecordManager.save(record);
		markWorkspaceResult(taskDefinition, jobId, result);
		auditService.executionEvent(result.isSuccess() ? EventType.EXECUTION_COMPLETED : EventType.EXECUTION_FAILED,
			taskDefinition, record.getExecutionId(), jobId, record.getId(), record.getStatus(), "deterministic");
		return result;
	}

	private void markWorkspaceResult(TaskDefinition taskDefinition, String jobId, ExecutionResult result) {
		if (executionWorkspaceService == null || result.isApprovalRequired()) return;
		String taskId = taskMetadataString(taskDefinition, "originalTaskId");
		if (taskId == null || taskId.isBlank()) taskId = taskDefinition.getId();
		if (result.isSuccess()) {
			executionWorkspaceService.markCompleted(taskId, jobId);
		}
		else if (ExecutionWorkspaceService.isWorkspacePreparationFailure(result)) {
			// FAILURE-DIAGNOSTICS-V1：只有 Workspace 创建/校验/trust/worktree 类失败才标 FAILED；
			// AI/Patch/Compile 等下游失败保持 Workspace 实际状态（READY/已产生变更），
			// 禁止用 Workspace 状态承载整个 PlanRun 的失败。
			executionWorkspaceService.markFailed(taskId, jobId, result.getMessage());
		}
	}

	/**
	 * PHASE-1A-CLOSURE：TOOL_STEP 的唯一业务执行+记录入口（调度层不得自行构造/保存
	 * ExecutionRecord）。执行工具（含可重试失败循环）、构造并保存 ExecutionRecord、
	 * 返回最终结果+重试快照，供 PlanScheduler 推进 StepRun/PlanRun 状态机。
	 */
	public ToolStepOutcome executeToolStep(ToolExecutionRequest request, ToolStepContext context,
			int maxToolRetries) {
		if (toolExecutionService == null) {
			throw new IllegalStateException("Deterministic tool execution service unavailable");
		}
		ToolExecutionResult result = null;
		List<ToolRetry> retries = new ArrayList<>();
		for (int attemptNumber = 0; attemptNumber <= maxToolRetries; attemptNumber++) {
			result = toolExecutionService.execute(request);
			if (result.success() || !FailureClassifier.isRetryable(result.failureClass())) {
				break;
			}
			retries.add(new ToolRetry(result.failureClass(), attemptNumber, result));
		}
		ExecutionRecord record = buildToolRecord(context, result);
		executionRecordManager.save(record);
		return new ToolStepOutcome(result, List.copyOf(retries), record.getId());
	}

	/**
	 * PHASE-1A-CLOSURE：TOOL_STEP 记录构造（原 PlanScheduler.persistToolRecord 迁入）。
	 * 字段语义与审计/诊断对齐：artifact 无（工具无产物文件）、errorCode=failureClass、
	 * workspace=工具实际 workingDirectory、attempt/planRun/stepRun 关联完整。
	 */
	private ExecutionRecord buildToolRecord(ToolStepContext context, ToolExecutionResult result) {
		ExecutionRecord record = new ExecutionRecord();
		record.setId("tool-" + UUID.randomUUID());
		record.setExecutionId(record.getId());
		record.setTaskId(context.taskId());
		record.setAgentName(context.agentName());
		record.setExecutorName("deterministic");
		record.setOperation(context.operation());
		record.setStatus(result.success() ? "SUCCESS" : "FAILED");
		record.setMessage(result.success() ? "Tool step succeeded" : "Tool step failed");
		record.setOutput(result.output());
		record.setExitCode(result.exitCode());
		record.setErrorCode(result.failureClass() == null ? null : result.failureClass().name());
		record.setErrorMessage(result.error());
		record.setPlanRunId(context.planRunId());
		record.setStepRunId(context.stepRunId());
		record.setAttemptId(context.attemptId());
		record.setWorkspace(context.workingDirectory());
		record.setExecutionType("TOOL_STEP");
		record.setValidationProfile(context.validationProfile());
		Instant now = Instant.now();
		record.setStartedAt(now.minusMillis(result.durationMs()));
		record.setCompletedAt(now);
		return record;
	}

	/**
	 * PHASE-1A-CLOSURE：TOOL→AI 最小 handoff 的只读查询（原 PlanScheduler.resolveInputs
	 * 直查 repository 的 fallback 迁入）。按 taskId+stepRunId 取 TOOL_STEP 记录 output
	 * 作为 artifact content；无匹配时返回 null（调用方按 required 语义 fail-closed）。
	 */
	public ExecutionArtifact findToolOutputArtifact(String taskId, String stepRunId,
			String artifactType, String artifactName) {
		return executionRecordManager.getAll().stream()
			.filter(record -> taskId.equals(record.getTaskId()))
			.filter(record -> stepRunId.equals(record.getStepRunId()))
			.filter(record -> record.getOutput() != null && !record.getOutput().isBlank())
			.findFirst()
			.map(record -> {
				ExecutionArtifact fallback = new ExecutionArtifact();
				fallback.setType(artifactType);
				fallback.setName(artifactName);
				fallback.setMediaType("text/plain");
				fallback.setContent(record.getOutput());
				return fallback;
			})
			.orElse(null);
	}

	private ExecutionContext operationContext(TaskDefinition taskDefinition, String jobId, String executionId) {
		ExecutionContext context = new ExecutionContext();
		context.setExecutionId(executionId); context.setJobId(jobId);
		String taskId = taskMetadataString(taskDefinition, "originalTaskId");
		context.setTaskId(taskId == null || taskId.isBlank() ? taskDefinition.getId() : taskId);
		context.setTaskName(taskDefinition.getName()); context.setDescription(taskDefinition.getDescription());
		context.setAgentName("deterministic"); context.setInput(taskDefinition.getDescription());
		context.setWorkspace(taskMetadataString(taskDefinition, "workspacePath"));
		context.setParameters(taskDefinition.getParameters()); context.getMetadata().putAll(taskDefinition.getMetadata());
		return context;
	}

	private void prepareWorkspace(TaskDefinition taskDefinition, ExecutionContext context) {
		if (!"READ_WRITE".equalsIgnoreCase(String.valueOf(context.getParameters().get("executionMode")))) return;
		if (executionWorkspaceService == null) {
			if (context.getWorkspace() == null || context.getWorkspace().isBlank()) throw new IllegalStateException("READ_WRITE workspace is required");
			return;
		}
		ExecutionWorkspace workspace = executionWorkspaceService.ensureReady(context);
        context.setWorkspace(workspace.getExecutionWorkspace());
        context.setExecutionBranch(workspace.getExecutionBranch());
		context.getMetadata().put("executionWorkspaceId", workspace.getId());
		context.getMetadata().put("sourceWorkspace", workspace.getSourceWorkspace());
        context.getMetadata().put("baseRevision", workspace.getBaseRevision());
        context.getMetadata().put("executionBranch", workspace.getExecutionBranch());
	}

	private ExecutionAttempt startAttempt(TaskDefinition taskDefinition, String jobId,
			String executionId, Instant startedAt, JobLease lease) {
		String attemptJobId = jobId != null ? jobId : executionId;
		int attemptNo = attemptRepository.getByJob(attemptJobId).size() + 1;
		ExecutionAttempt attempt = new ExecutionAttempt(UUID.randomUUID().toString(),
			attemptJobId, attemptNo);
		attempt.setExecutionId(executionId);
		if (lease != null) {
			attempt.applyLease(lease);
		}
		attempt.markRunning(startedAt);
		return attempt;
	}

	private void finishAttempt(ExecutionAttempt attempt, ExecutionResult result) {
		if (result.isApprovalRequired() || result.isSuccess()) {
			attempt.markSucceeded(Instant.now());
		}
		else {
			attempt.markFailed(EXECUTOR_FAILURE, Instant.now());
		}
		attemptRepository.save(attempt);
	}

	private void failAttempt(ExecutionAttempt attempt, String failureCode) {
		attempt.markFailed(failureCode, Instant.now());
		attemptRepository.save(attempt);
	}

	private ExecutionContext createContext(TaskDefinition taskDefinition, AgentDefinition agent, String jobId,
			String executionId) {
		ExecutionContext context = new ExecutionContext();
		context.setExecutionId(executionId);
		context.setJobId(jobId);
		String originalTaskId = taskMetadataString(taskDefinition, "originalTaskId");
		context.setTaskId(originalTaskId == null || originalTaskId.isBlank()
			? taskDefinition.getId() : originalTaskId);
		context.setTaskName(taskDefinition.getName());
		context.setDescription(taskDefinition.getDescription());
		context.setAgentName(agent.getName());
		context.setInput(taskDefinition.getDescription());
		String workspacePath = taskMetadataString(taskDefinition, "workspacePath");
		String executionMode = taskMetadataString(taskDefinition, "executionMode");
		// V1.1 placeholder：READ_ONLY task 实际需要写代码时的 MODE_CONFLICT preflight 未实现；
		// V1 不把 mode 冲突表现成模型解析错误（模型错误已 fail-closed，见 ModelResolver）。
		context.setWorkspace(workspacePath == null || workspacePath.isBlank()
			? (!"READ_WRITE".equalsIgnoreCase(executionMode) ? System.getProperty("user.dir") : null) : workspacePath);
		context.setProjectId(taskMetadataString(taskDefinition, "projectId"));
		if (taskDefinition.getMetadata() != null) {
			context.getMetadata().putAll(taskDefinition.getMetadata());
		}
		Map<String, Object> parameters = new LinkedHashMap<>();
		if (taskDefinition.getParameters() != null) {
			parameters.putAll(taskDefinition.getParameters());
		}
		mergeExecutorConfig(parameters, agent.getExecutorConfig());
		if (executionMode != null) {
			parameters.put("executionMode", executionMode);
			if ("READ_ONLY".equals(executionMode)) {
				parameters.put("sandbox", "read-only");
				Object coding = parameters.get("coding");
				if (coding instanceof Map<?, ?> source) {
					Map<String, Object> safeCoding = new LinkedHashMap<>();
					source.forEach((key, value) -> safeCoding.put(String.valueOf(key), value));
					safeCoding.put("sandbox", "read-only");
					parameters.put("coding", Map.copyOf(safeCoding));
				}
			}
		}
		context.setParameters(parameters);
		return context;
	}

	private void mergeExecutorConfig(Map<String, Object> parameters, Map<String, Object> executorConfig) {
		if (executorConfig == null) {
			return;
		}
		for (Map.Entry<String, Object> entry : executorConfig.entrySet()) {
			Object value = entry.getValue();
			// Never let a blank agent default (e.g. an empty model) clobber task-provided values.
			if (value instanceof String text && text.isBlank()) {
				continue;
			}
			if ("model".equals(entry.getKey())) {
				// The agent's configured default model id is the Auto fallback; the resolved
				// model is written by the executor and must not be conflated with it.
				parameters.put("agentDefaultModelId", value);
				continue;
			}
			parameters.put(entry.getKey(), value);
		}
	}

	private void applyModelResolutionFailure(ExecutionResult result, Exception exception) {
		if (!(exception instanceof ModelResolutionException resolution)) {
			return;
		}
		result.getMetadata().put("errorCode", resolution.code().name());
		result.getMetadata().put("errorMessage", resolution.getMessage());
	}

	private String executorFailureMessage(AgentExecutor executor, Exception exception) {
		String detail = exception.getMessage();
		if (detail == null || detail.isBlank()) {
			detail = exception.getClass().getSimpleName();
		}
		return "Executor " + executor.getType() + " failed: " + detail;
	}

	private ExecutionResult failedResult(String message) {
		ExecutionResult result = new ExecutionResult();
		result.setSuccess(false);
		result.setMessage(message);
		result.setOutput(null);
		return result;
	}

	private ExecutionReport createReport(TaskDefinition taskDefinition, String agentName,
			ExecutionResult result) {
		ExecutionReport report = new ExecutionReport();
		String originalTaskId = taskMetadataString(taskDefinition, "originalTaskId");
		report.setTaskId(originalTaskId == null || originalTaskId.isBlank()
			? taskDefinition.getId() : originalTaskId);
		report.setAgentName(agentName);
		report.setSuccess(result.isSuccess());
		report.setOutput(result.getOutput());
		report.setBeforeGitStatus(artifactContent(result, "git-status-before"));
		report.setAfterGitDiff(artifactContent(result, "git-diff"));
		// FAILURE-DIAGNOSTICS-V1：异常类型/堆栈摘要随 report 列持久化（服务端审计保留）。
		report.setExceptionType(resultMetadataString(result, "exceptionType"));
		report.setStackTrace(resultMetadataString(result, "stackTrace"));
		return report;
	}

	private String resultMetadataString(ExecutionResult result, String key) {
		Object value = result.getMetadata().get(key);
		return value == null ? null : String.valueOf(value);
	}

	/** 堆栈摘要（前 40 帧 / 4000 字符），完整堆栈保留在日志与审计。 */
	private static String stackTraceOf(Exception exception) {
		java.io.StringWriter writer = new java.io.StringWriter();
		exception.printStackTrace(new java.io.PrintWriter(writer));
		String trace = writer.toString();
		if (trace.length() <= 4000) {
			return trace;
		}
		return trace.substring(0, 4000) + "…[truncated]";
	}

	private ExecutionRecord createRecord(TaskDefinition taskDefinition, String agentName,
			String executorName,
			ExecutionResult result, ExecutionReport report, ExecutionContext context,
			Instant startedAt, ExecutionAttempt attempt) {
		ExecutionRecord record = new ExecutionRecord();
		record.setId(UUID.randomUUID().toString());
		String originalTaskId = taskMetadataString(taskDefinition, "originalTaskId");
		record.setTaskId(originalTaskId == null || originalTaskId.isBlank()
			? taskDefinition.getId() : originalTaskId);
		record.setAgentName(agentName);
		record.setExecutorName(executorName);
		record.setOperation(taskDefinition.getOperation() == null ? null : taskDefinition.getOperation().operation());
		record.setStatus(result.isApprovalRequired() ? "WAITING_APPROVAL"
			: result.isSuccess() ? "SUCCESS" : "FAILED");
		record.setMessage(result.getMessage());
		record.setOutput(result.getOutput());
		record.setArtifacts(new java.util.ArrayList<>(result.getArtifacts()));
		record.setExecutionId(context == null ? null : context.getExecutionId());
		record.setJobId(context == null ? null : context.getJobId());
		record.setPlanRunId(taskMetadataString(taskDefinition, "planRunId"));
		record.setStepRunId(taskMetadataString(taskDefinition, "stepRunId"));
		String metadataAttemptId = taskMetadataString(taskDefinition, "attemptId");
		record.setAttemptId(metadataAttemptId != null ? metadataAttemptId : attempt.getId());
		String resultWorkspace = metadataString(result, "workspace");
		record.setWorkspace(resultWorkspace != null ? resultWorkspace
			: (context == null ? null : context.getWorkspace()));
		record.setSandbox(metadataString(result, "sandbox"));
		record.setApprovalId(result.getApprovalId() != null ? result.getApprovalId()
			: contextMetadataString(context, "approvalId"));
		record.setBranch(metadataString(result, "branch"));
		record.setBeforeHead(metadataString(result, "beforeHead"));
		record.setAfterHead(metadataString(result, "afterHead"));
		record.setExitCode(metadataInteger(result, "exitCode"));
		record.setCodexThreadId(metadataString(result, "codexThreadId"));
		record.setRequestedModelId(metadataString(result, "requestedModelId"));
		record.setResolvedModelId(metadataString(result, "resolvedModelId"));
		record.setModelProvider(metadataString(result, "modelProvider"));
		record.setModelExecutor(metadataString(result, "modelExecutor"));
		record.setRouteSnapshot(context == null ? null : context.getRouteSnapshot());
		record.setErrorCode(metadataString(result, "errorCode"));
		record.setErrorMessage(metadataString(result, "errorMessage"));
		record.setStartedAt(startedAt);
		record.setCompletedAt(Instant.now());
		record.setReport(report);
		return record;
	}

	private String artifactContent(ExecutionResult result, String type) {
		return result.getArtifacts().stream()
			.filter(artifact -> type.equals(artifact.getType()))
			.map(ExecutionArtifact::getContent)
			.findFirst()
			.orElse(null);
	}

	private String metadataString(ExecutionResult result, String key) {
		Object value = result.getMetadata().get(key);
		return value instanceof String text ? text : null;
	}

	private Integer metadataInteger(ExecutionResult result, String key) {
		Object value = result.getMetadata().get(key);
		return value instanceof Number number ? number.intValue() : null;
	}

	private String contextMetadataString(ExecutionContext context, String key) {
		if (context == null) {
			return null;
		}
		Object value = context.getMetadata().get(key);
		return value instanceof String text ? text : null;
	}

	private String taskMetadataString(TaskDefinition taskDefinition, String key) {
		if (taskDefinition.getMetadata() == null) {
			return null;
		}
		Object value = taskDefinition.getMetadata().get(key);
		return value instanceof String text ? text : null;
	}
}

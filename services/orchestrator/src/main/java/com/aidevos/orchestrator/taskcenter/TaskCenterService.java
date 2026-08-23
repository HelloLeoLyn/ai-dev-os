package com.aidevos.orchestrator.taskcenter;

import java.util.ArrayList;
import java.util.Comparator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

import com.aidevos.orchestrator.agentcoordinator.AgentCoordinatorService;
import com.aidevos.orchestrator.approval.ApprovalStatus;
import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.modelrouter.TaskType;
import com.aidevos.orchestrator.planner.NaturalGoalClassifier;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.plan.run.PlanRunStatus;
import com.aidevos.orchestrator.plan.schedule.PlanScheduler;
import com.aidevos.orchestrator.planner.PlanningRequest;
import com.aidevos.orchestrator.planner.PlanningResult;
import com.aidevos.orchestrator.planner.PlannerService;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.aidevos.orchestrator.analysis.AnalysisProjectionCoordinator;
import com.aidevos.orchestrator.change.ExecutionCompletionHandoffService;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryPipelineService;
import com.aidevos.orchestrator.delivery.DeliveryStatus;
import com.aidevos.orchestrator.plan.PlanStep;

/**
 * Unified task entry point: User Request -> Task -> Plan -> Approval ->
 * Execution -> Result. Planning, approval and execution are delegated to the
 * existing planner/approval/plan-run flow; this service only tracks the task
 * lifecycle and derives its status from those components.
 */
@Service
public class TaskCenterService {

	private static final String DEFAULT_PLANNER = "hermes";

	private final TaskRepository repository;
	private final PlannerService plannerService;
	private final PlanApprovalService approvalService;
	private final PlanRunRepository planRunRepository;
	private final AuditService auditService;
	private final PlanScheduler planScheduler;
	private AgentCoordinatorService agentCoordinatorService;
	private AnalysisProjectionCoordinator analysisProjectionCoordinator;
	private ExecutionCompletionHandoffService completionHandoff;
	private DeliveryPipelineService deliveryPipelineService;
	// CHANGESET-HANDOFF-FIX-V2：project() 内部会 tasks.getTask() → refresh()，
	// 若无重入保护会无限递归（refresh → project → getTask → refresh → ...）。
	// handoff 进行中时不再重复触发；project() 幂等查重保证不重复生成。
	private final ThreadLocal<Boolean> handoffInProgress =
		ThreadLocal.withInitial(() -> Boolean.FALSE);

	@Autowired(required = false)
	public void setCompletionHandoff(@Lazy ExecutionCompletionHandoffService service) {
		this.completionHandoff = service;
	}

	@Autowired(required = false)
	public void setDeliveryPipelineService(@Lazy DeliveryPipelineService service) {
		this.deliveryPipelineService = service;
	}

	public TaskCenterService(PlannerService plannerService,
			PlanApprovalService approvalService, PlanRunRepository planRunRepository) {
		this(plannerService, approvalService, planRunRepository, null, AuditService.noop(),
			new InMemoryTaskRepository(), null);
	}

	public TaskCenterService(PlannerService plannerService,
			PlanApprovalService approvalService, PlanRunRepository planRunRepository,
			@Lazy AgentCoordinatorService agentCoordinatorService, AuditService auditService) {
		this(plannerService, approvalService, planRunRepository, agentCoordinatorService,
			auditService, new InMemoryTaskRepository(), null);
	}

	public TaskCenterService(PlannerService plannerService,
			PlanApprovalService approvalService, PlanRunRepository planRunRepository,
			@Lazy AgentCoordinatorService agentCoordinatorService, AuditService auditService,
			TaskRepository repository) {
		this(plannerService, approvalService, planRunRepository, agentCoordinatorService,
			auditService, repository, null);
	}

	@Autowired
	public TaskCenterService(PlannerService plannerService,
			PlanApprovalService approvalService, PlanRunRepository planRunRepository,
			@Lazy AgentCoordinatorService agentCoordinatorService, AuditService auditService,
			TaskRepository repository, @Lazy PlanScheduler planScheduler) {
		this.plannerService = plannerService;
		this.approvalService = approvalService;
		this.planRunRepository = planRunRepository;
		this.agentCoordinatorService = agentCoordinatorService;
		this.auditService = auditService;
		this.repository = repository;
		this.planScheduler = planScheduler;
	}

	/**
	 * Associates the agent coordinator used by the closed-loop execution entry.
	 * Constructor injection is not possible because the coordinator also depends
	 * on this service; Spring resolves the cycle through @Lazy and tests wire it
	 * explicitly.
	 */
	public void setAgentCoordinatorService(AgentCoordinatorService agentCoordinatorService) {
		this.agentCoordinatorService = agentCoordinatorService;
	}

	@Autowired(required = false)
	public void setAnalysisProjectionCoordinator(AnalysisProjectionCoordinator coordinator) {
		this.analysisProjectionCoordinator = coordinator;
	}

	public TaskRecord createTask(CreateTaskRequest request) {
		return createTask(request, null);
	}

	public TaskRecord createTask(CreateTaskRequest request, String workspacePath) {
		return createTask(request, workspacePath, null);
	}

	public synchronized TaskRecord createTask(CreateTaskRequest request, String workspacePath,
			String sourceBacklogItemId) {
		String taskId = sourceBacklogItemId == null || sourceBacklogItemId.isBlank()
			? "task-" + UUID.randomUUID()
			: "task-" + UUID.nameUUIDFromBytes(("backlog:" + sourceBacklogItemId.trim())
				.getBytes(StandardCharsets.UTF_8));
		TaskRecord existing = repository.get(taskId);
		if (existing != null) return existing;
		// MODE-ROUTING-PRIORITY-FIX：显式 executionMode 最高优先级，Goal 文本不得覆盖；
		// 仅未指定（null）时才按 Goal 推断（audit/只读 → READ_ONLY，code change → READ_WRITE）。
		ExecutionMode mode = request.executionMode();
		if (mode == null) {
			ExecutionMode inferred = NaturalGoalClassifier.inferExecutionMode(request.goal());
			mode = inferred != null ? inferred : ExecutionMode.READ_WRITE;
		}
		TaskRecord task = new TaskRecord(taskId, request.name(), request.description(),
			request.projectId(), request.workspaceId(), mode, sourceBacklogItemId,
			request.requestedModelId());
		repository.save(task);
		auditService.taskSubmitted(taskId,
			"User submitted task", Map.of("name", request.name(),
				"projectId", request.projectId() == null ? "default" : request.projectId()));
		try {
			PlanningResult result = plannerService.createPlan(new PlanningRequest(taskId,
				request.goal(), plannerName(request), null, null,
				planningInput(task, workspacePath), null,
				planningMetadata(task, workspacePath)));
			if (result.success() && result.plan() != null) {
				PlanApprovalRequest approval = approvalService.create(taskId, result.plan());
				task.markPlanning(approval.getId());
			}
			else {
				task.markFailed(joinErrors(result.errors()));
			}
		}
		catch (RuntimeException exception) {
			task.markFailed(errorMessage(exception));
		}
		repository.save(task);
		return task;
	}

	private Map<String, Object> planningInput(TaskRecord task, String workspacePath) {
		if (task.getExecutionMode() != ExecutionMode.READ_ONLY
				|| workspacePath == null || workspacePath.isBlank()) {
			return Map.of();
		}
		return Map.of("taskType", "project-analysis", "workspacePath", workspacePath,
			"executionMode", ExecutionMode.READ_ONLY.name());
	}

	/**
	 * Registers a task record directly without the interactive planning and
	 * approval flow. Used by the autonomous goal manager when it generates
	 * tasks for a goal into the orchestrator task pool.
	 */
	public TaskRecord registerTask(TaskRecord task) {
		if (task == null || task.getTaskId() == null || task.getTaskId().isBlank()) {
			throw new IllegalArgumentException("Task is required");
		}
		if (repository.get(task.getTaskId()) == null) {
			repository.save(task);
		}
		auditService.adminEvent(EventType.USER_OPERATION, "task", task.getTaskId(), "SYSTEM",
			"Autonomous goal generated task", Map.of("name",
				task.getName() == null ? "" : task.getName(), "projectId",
				task.getProjectId() == null ? "default" : task.getProjectId()));
		return task;
	}

	public List<TaskRecord> listTasks() {
		List<TaskRecord> result = new ArrayList<>(repository.list());
		result.forEach(this::refresh);
		result.sort(Comparator.comparing(TaskRecord::getCreatedAt).reversed());
		return result;
	}

	public Optional<TaskRecord> getTask(String taskId) {
		TaskRecord task = repository.get(taskId);
		if (task != null) {
			refresh(task);
		}
		return Optional.ofNullable(task);
	}

	/**
	 * Closed-loop development entry: an APPROVED task runs through the agent
	 * coordinator (collaboration plan -> coding -> testing) which updates the
	 * task status, records executions and persists memory. The legacy plan-run
	 * flow is untouched.
	 */
	public TaskRecord execute(String taskId) {
		return execute(taskId, TaskType.GENERAL);
	}

	public TaskRecord execute(String taskId, TaskType taskType) {
		TaskRecord task = repository.get(taskId);
		if (task == null) {
			throw new IllegalArgumentException("Task not found: " + taskId);
		}
		refresh(task);
		if (task.getStatus() != TaskStatus.APPROVED) {
			throw new IllegalArgumentException("Task is not approved: " + taskId);
		}
		TaskType type = taskType == null ? TaskType.GENERAL : taskType;
		// V1-FINAL-CLOSEOUT：MODE_CONFLICT preflight——READ_ONLY + 明显写代码任务，
		// 在进入 AI 执行前 fail closed，明确报 MODE_CONFLICT 而非 model/executor 错误。
		if (task.getExecutionMode() == ExecutionMode.READ_ONLY
				&& type == TaskType.CODE_GENERATION) {
			throw new TaskModeConflictException(
				"MODE_CONFLICT: READ_ONLY task cannot run CODE_GENERATION (write required). "
					+ "Use READ_WRITE mode for code tasks.");
		}
		if (agentCoordinatorService == null) {
			throw new IllegalStateException("Agent coordinator is not configured");
		}
		auditService.taskEvent(EventType.USER_OPERATION, taskId, task.getStatus().name(),
			TaskStatus.RUNNING.name(), "Task execution started",
			Map.of("taskType", type.name()));
		agentCoordinatorService.createCollaborationPlan(taskId, type);
		repository.save(task);
		return task;
	}

	public List<TaskRecord> listTasksByProject(String projectId) {
		List<TaskRecord> result = new ArrayList<>(repository.listByProject(projectId));
		result.forEach(this::refresh);
		return result;
	}

	public void saveTask(TaskRecord task) {
		if (task != null) {
			repository.save(task);
		}
	}

	public synchronized TaskRecord approve(String taskId, String approver) {
		TaskRecord task = requireTask(taskId);
		PlanApprovalRequest approval = requireTaskApproval(task);
		if (task.getStatus() != TaskStatus.PLANNING && task.getStatus() != TaskStatus.APPROVED
				&& task.getStatus() != TaskStatus.RUNNING) {
			throw new IllegalStateException("Task cannot be approved from state: " + task.getStatus());
		}
		if (approval.getStatus() == ApprovalStatus.REJECTED) {
			throw new IllegalStateException("Task plan approval has been rejected");
		}
		if (approval.getStatus() == ApprovalStatus.PENDING) {
			approval = approvalService.approve(approval.getId(), approver);
		}
		else if (approval.getStatus() != ApprovalStatus.APPROVED
				&& approval.getStatus() != ApprovalStatus.CONSUMED) {
			throw new IllegalStateException("Task plan approval cannot be approved from state: "
				+ approval.getStatus());
		}
		String runId = planRunRepository.findRunIdByApproval(approval.getId());
		if (runId == null) {
			if (planScheduler == null) {
				throw new IllegalStateException("Plan scheduler is not configured");
			}
			try {
				PlanRun run = planScheduler.start(approval.getId());
				runId = run.getId();
			}
			catch (IllegalStateException exception) {
				runId = planRunRepository.findRunIdByApproval(approval.getId());
				if (runId == null) {
					throw exception;
				}
			}
		}
		TaskStatus before = task.getStatus();
		task.setPlanRunId(runId);
		task.markRunning();
		repository.save(task);
		if (before != TaskStatus.RUNNING) {
			auditService.taskEvent(EventType.TASK_RUNNING, taskId, before.name(),
				TaskStatus.RUNNING.name(), "Approved task execution started",
				Map.of("approvalId", approval.getId(), "planRunId", runId));
		}
		return task;
	}

	/**
	 * V1-FINAL-CLOSEOUT：Task Cancel 最小闭环。
	 * 非终态任务 → CANCELLED 终态；已有 PlanRun 一并 ABORTED（PlanScheduler 不再推进）；
	 * 不启动/继续 DeliveryPipeline；保留 Workspace/Audit/Timeline；重复 Cancel 幂等。
	 */
	public synchronized TaskRecord cancel(String taskId) {
		TaskRecord task = requireTask(taskId);
		if (task.getStatus() == TaskStatus.CANCELLED) {
			return task; // 重复 Cancel 幂等
		}
		TaskStatus status = task.getStatus();
		if (status == TaskStatus.SUCCESS || status == TaskStatus.FAILED
				|| status == TaskStatus.COMPLETED || status == TaskStatus.REJECTED) {
			throw new IllegalStateException("Task already in terminal state: " + status);
		}
		String planRunId = task.getPlanRunId();
		if (planRunId != null && !planRunId.isBlank()) {
			PlanRun run = planRunRepository.get(planRunId);
			if (run != null && run.getStatus() != PlanRunStatus.ABORTED
					&& run.getStatus() != PlanRunStatus.SUCCESS
					&& run.getStatus() != PlanRunStatus.FAILED) {
				run.markAborted("Task cancelled: " + taskId, Instant.now());
				planRunRepository.save(run);
			}
		}
		task.markCancelled();
		repository.save(task);
		auditService.taskEvent(EventType.TASK_CANCELLED, taskId, status.name(),
			TaskStatus.CANCELLED.name(), "Task cancelled by user", Map.of());
		return task;
	}

	public synchronized TaskRecord reject(String taskId, String approver, String reason) {
		TaskRecord task = requireTask(taskId);
		PlanApprovalRequest approval = requireTaskApproval(task);
		if (task.getStatus() != TaskStatus.PLANNING && task.getStatus() != TaskStatus.REJECTED) {
			throw new IllegalStateException("Task cannot be rejected from state: " + task.getStatus());
		}
		if (approval.getStatus() == ApprovalStatus.APPROVED
				|| approval.getStatus() == ApprovalStatus.CONSUMED) {
			throw new IllegalStateException("Approved task plan cannot be rejected");
		}
		if (approval.getStatus() == ApprovalStatus.PENDING) {
			approval = approvalService.reject(approval.getId(), approver, reason);
		}
		else if (approval.getStatus() != ApprovalStatus.REJECTED) {
			throw new IllegalStateException("Task plan approval cannot be rejected from state: "
				+ approval.getStatus());
		}
		if (planRunRepository.findRunIdByApproval(approval.getId()) != null) {
			throw new IllegalStateException("Rejected task plan already has a PlanRun");
		}
		TaskStatus before = task.getStatus();
		task.markRejected(approval.getRejectionReason());
		repository.save(task);
		if (before != TaskStatus.REJECTED) {
			auditService.taskEvent(EventType.TASK_REJECTED, taskId, before.name(),
				TaskStatus.REJECTED.name(), "Task plan rejected",
				Map.of("approvalId", approval.getId(), "reason",
					approval.getRejectionReason()));
		}
		return task;
	}

	private TaskRecord requireTask(String taskId) {
		TaskRecord task = repository.get(taskId);
		if (task == null) {
			throw new IllegalArgumentException("Task not found: " + taskId);
		}
		return task;
	}

	private PlanApprovalRequest requireTaskApproval(TaskRecord task) {
		if (task.getApprovalId() == null || task.getApprovalId().isBlank()) {
			throw new IllegalStateException("Task has no plan approval");
		}
		PlanApprovalRequest approval = approvalService.get(task.getApprovalId());
		if (approval == null) {
			throw new IllegalStateException("Task plan approval not found: "
				+ task.getApprovalId());
		}
		if (!task.getTaskId().equals(approval.getRequestId())) {
			throw new IllegalStateException("Task and plan approval requestId do not match");
		}
		return approval;
	}

	private void refresh(TaskRecord task) {
		TaskStatus before = task.getStatus();
		String beforeRunId = task.getPlanRunId();
		if (task.getStatus() == TaskStatus.SUCCESS || task.getStatus() == TaskStatus.COMPLETED
				|| task.getStatus() == TaskStatus.REJECTED) {
			return;
		}
		// V1 Final Gate：FAILED 是终态，唯一例外是 retry 后对应 PlanRun 已 SUCCESS 的恢复场景。
		if (task.getStatus() == TaskStatus.FAILED) {
			recoverFailedTaskIfRunSucceeded(task);
			return;
		}
		String approvalId = task.getApprovalId();
		if (approvalId == null) {
			return;
		}
		PlanApprovalRequest approval = approvalService.get(approvalId);
		if (approval == null) {
			return;
		}
		if (approval.getStatus() == ApprovalStatus.APPROVED
				&& task.getStatus() == TaskStatus.PLANNING) {
			task.markApproved();
			repository.save(task);
		}
		String runId = planRunRepository.findRunIdByApproval(approvalId);
		if (runId == null) {
			return;
		}
		PlanRun run = planRunRepository.get(runId);
		if (run == null) {
			return;
		}
		task.setPlanRunId(runId);
		// CLOSED-LOOP-FIX-V1：Task SUCCESS 语义与 ExecutionMode 解耦。
		// READ_ONLY：Execution/Result 完成 → Task SUCCESS（保持原语义）。
		// READ_WRITE + requiresWorkspaceChange：PlanRun SUCCESS 不得直接 Task SUCCESS，
		// 必须等 DeliveryPipeline COMPLETE（Delivery FAILED 时也不得假 SUCCESS，交 Recovery）。
		switch (run.getStatus()) {
			case SUCCESS -> {
				if (isDeliveryBoundReadWrite(task, run)) {
					applyDeliveryBoundSuccess(task, run);
				}
				else {
					task.markSuccess();
				}
			}
			case FAILED, REPLAN_REQUIRED -> task.markFailed(run.getError());
			case RUNNING, WAITING_APPROVAL -> task.markRunning();
			default -> {
				// DRAFT: the plan run exists but has not started; keep current status.
			}
		}
		if (before != task.getStatus() || !java.util.Objects.equals(beforeRunId, task.getPlanRunId())) {
			repository.save(task);
			boolean nowSuccess = before != TaskStatus.SUCCESS && task.getStatus() == TaskStatus.SUCCESS;
			if (nowSuccess && analysisProjectionCoordinator != null) {
				analysisProjectionCoordinator.schedule(task.getTaskId());
			}
		}
		// CHANGESET-HANDOFF-FIX-V2：completionHandoff 不再依赖“状态/runId 变化”守卫。
		// delivery-bound Task 在 approve() 时已 setPlanRunId，PlanRun SUCCESS 后状态保持
		// RUNNING（before==status 且 beforeRunId==planRunId）→ 原守卫永不进入 → ChangeSet
		// 永不生成（CHANGESET_HANDOFF_NOT_TRIGGERED）。改为基于业务状态投影独立触发：
		// READ_WRITE + PlanRun SUCCESS 即调用 project()；project() 内部按 executionId/
		// workspaceId 幂等查重，重复 refresh 不会重复生成 ChangeSet/pipeline。
		// 重入保护：project() 内部会 tasks.getTask() → refresh() → 再次触发 project()，
		// 必须防止无限递归（StackOverflowError）。
		if (completionHandoff != null
				&& task.getExecutionMode() == ExecutionMode.READ_WRITE
				&& run.getStatus() == PlanRunStatus.SUCCESS) {
			triggerCompletionHandoff(task.getTaskId(), runId);
		}
	}

	/**
	 * CHANGESET-HANDOFF-FIX-V2：带重入保护地触发 ChangeSet 生成。
	 * project() 内部会 tasks.getTask() → refresh()，若此处不加保护会无限递归
	 * （refresh → project → getTask → refresh → ... → StackOverflowError）。
	 * 幂等性由 project() 内部按 executionId/workspaceId 查重保证。
	 */
	private void triggerCompletionHandoff(String taskId, String runId) {
		if (completionHandoff == null || handoffInProgress.get()) {
			return;
		}
		handoffInProgress.set(Boolean.TRUE);
		try {
			completionHandoff.project(taskId, runId);
		}
		finally {
			handoffInProgress.set(Boolean.FALSE);
		}
	}

	/**
	 * CLOSED-LOOP-FIX-V1：READ_WRITE 且 Plan 含 requiresWorkspaceChange step 的任务
	 * 绑定 Delivery 链——PlanRun SUCCESS 不直接等于 Task SUCCESS。
	 */
	private boolean isDeliveryBoundReadWrite(TaskRecord task, PlanRun run) {
		if (task.getExecutionMode() != ExecutionMode.READ_WRITE) {
			return false;
		}
		if (run == null || run.getPlan() == null) {
			return false;
		}
		return run.getPlan().steps().stream().anyMatch(PlanStep::requiresWorkspaceChange);
	}

	/**
	 * CLOSED-LOOP-FIX-V1：delivery-bound Task 的 PlanRun SUCCESS 语义。
	 * - DeliveryPipeline COMPLETE → Task SUCCESS（唯一合法终态）
	 * - DeliveryPipeline FAILED → 不得 SUCCESS（保持 RUNNING，交 Recovery）
	 * - 无 pipeline / RUNNING / WAITING → 保持 RUNNING（等待 Delivery 推进）
	 */
	private void applyDeliveryBoundSuccess(TaskRecord task, PlanRun run) {
		DeliveryPipeline pipeline = deliveryPipelineService == null
			? null : deliveryPipelineService.get(task.getTaskId());
		if (pipeline != null && pipeline.getStatus() == DeliveryStatus.COMPLETE) {
			task.markSuccess();
		}
		else if (pipeline != null && pipeline.getStatus() == DeliveryStatus.FAILED) {
			task.markRunning();
		}
		else {
			task.markRunning();
		}
	}

	/**
	 * V1 Final Gate：FAILED Task 的恢复场景。仅当对应 PlanRun 已 SUCCESS（retry 恢复成功）
	 * 时，允许 Task 从 FAILED 更新为 SUCCESS，并复用现有 completionHandoff 生成 ChangeSet。
	 * 其他终态语义（SUCCESS/COMPLETED/REJECTED）保持不变；PlanRun 非 SUCCESS 时保持 FAILED。
	 */
	private void recoverFailedTaskIfRunSucceeded(TaskRecord task) {
		String approvalId = task.getApprovalId();
		if (approvalId == null) {
			return;
		}
		String runId = planRunRepository.findRunIdByApproval(approvalId);
		if (runId == null) {
			return;
		}
		PlanRun run = planRunRepository.get(runId);
		if (run == null || run.getStatus() != PlanRunStatus.SUCCESS) {
			return;
		}
		task.setPlanRunId(runId);
		// CLOSED-LOOP-FIX-V1：READ_WRITE + requiresWorkspaceChange 的 FAILED 恢复同样
		// 不得直接 markSuccess——必须等 DeliveryPipeline COMPLETE，否则绕过 Delivery 假 SUCCESS。
		if (isDeliveryBoundReadWrite(task, run)) {
			applyDeliveryBoundSuccess(task, run);
			repository.save(task);
			// CHANGESET-HANDOFF-FIX-V2：FAILED 恢复的 delivery-bound 分支同样需要
			// ChangeSet 才能推进 Delivery（与 refresh() 主路径同一根因——handoff 不得
			// 依赖 Task 状态变化触发）。带重入保护，防 project() → getTask() → refresh()
			// 无限递归。
			triggerCompletionHandoff(task.getTaskId(), runId);
			return;
		}
		task.markSuccess();
		repository.save(task);
		if (analysisProjectionCoordinator != null) {
			analysisProjectionCoordinator.schedule(task.getTaskId());
		}
		triggerCompletionHandoff(task.getTaskId(), runId);
	}

	private Map<String, Object> planningMetadata(TaskRecord task, String workspacePath) {
		Map<String, Object> metadata = new java.util.LinkedHashMap<>();
		metadata.put("projectId", task.getProjectId());
		metadata.put("workspaceId", task.getWorkspaceId() == null ? "" : task.getWorkspaceId());
		metadata.put("workspacePath", workspacePath == null ? "" : workspacePath);
		metadata.put("executionMode", task.getExecutionMode().name());
		metadata.put("requestedModelId", task.getRequestedModelId() == null ? "" : task.getRequestedModelId());
		if (task.getExecutionMode() == ExecutionMode.READ_ONLY
				&& workspacePath != null && !workspacePath.isBlank()) {
			metadata.put("taskType", "project-analysis");
		}
		return Map.copyOf(metadata);
	}

	private String plannerName(CreateTaskRequest request) {
		return request.plannerName() == null || request.plannerName().isBlank()
			? DEFAULT_PLANNER : request.plannerName();
	}

	private String joinErrors(List<String> errors) {
		return errors == null || errors.isEmpty()
			? "Planning failed" : String.join(", ", errors);
	}

	private String errorMessage(RuntimeException exception) {
		return exception.getMessage() == null || exception.getMessage().isBlank()
			? exception.getClass().getSimpleName() : exception.getMessage();
	}
}

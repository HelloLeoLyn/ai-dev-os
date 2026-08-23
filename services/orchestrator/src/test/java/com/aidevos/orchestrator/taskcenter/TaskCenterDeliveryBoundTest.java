package com.aidevos.orchestrator.taskcenter;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.aidevos.orchestrator.change.ExecutionCompletionHandoffService;
import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryPipelineService;
import com.aidevos.orchestrator.delivery.DeliveryStatus;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.Plan;
import com.aidevos.orchestrator.plan.PlanStatus;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.RetryPolicy;
import com.aidevos.orchestrator.plan.StepStatus;
import com.aidevos.orchestrator.plan.approval.PlanApprovalRequest;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.plan.run.PlanRun;
import com.aidevos.orchestrator.plan.run.PlanRunRepository;
import com.aidevos.orchestrator.planner.PlanningResult;
import com.aidevos.orchestrator.planner.PlannerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CLOSED-LOOP-FIX-V1：Task SUCCESS 语义与 ExecutionMode 解耦的回归测试。
 *
 * READ_ONLY：PlanRun SUCCESS → Task SUCCESS（原语义保持）。
 * READ_WRITE + requiresWorkspaceChange：PlanRun SUCCESS 不得直接 Task SUCCESS；
 * 仅 DeliveryPipeline COMPLETE 允许 Task SUCCESS；Delivery FAILED 时 Task 不得 SUCCESS。
 */
class TaskCenterDeliveryBoundTest {

	private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

	private PlannerService plannerService;
	private PlanApprovalService approvalService;
	private PlanRunRepository planRunRepository;
	private DeliveryPipelineService deliveryPipelineService;
	private TaskCenterService service;

	/** Plan 含 requiresWorkspaceChange step（READ_WRITE 写代码任务形态）。 */
	private static final Plan RW_PLAN = new Plan("plan-rw", 1, "goal", PlanStatus.DRAFT,
		List.of(new PlanStep("step-1", "Modify code", "desc", StepStatus.PLANNED, null,
			Map.of(), List.of(), null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, true)),
		List.of(), null, NOW);

	/** Plan 无 requiresWorkspaceChange step（只读/无写代码任务形态）。 */
	private static final Plan RO_PLAN = new Plan("plan-ro", 1, "goal", PlanStatus.DRAFT,
		List.of(new PlanStep("step-1", "Analyze", "desc", StepStatus.PLANNED, null,
			Map.of(), List.of(), null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, false)),
		List.of(), null, NOW);

	@BeforeEach
	void setUp() {
		plannerService = mock(PlannerService.class);
		approvalService = mock(PlanApprovalService.class);
		planRunRepository = mock(PlanRunRepository.class);
		deliveryPipelineService = mock(DeliveryPipelineService.class);
		service = new TaskCenterService(plannerService, approvalService, planRunRepository);
		service.setDeliveryPipelineService(deliveryPipelineService);
	}

	private TaskRecord createApprovedTask(Plan plan, ExecutionMode mode) {
		when(plannerService.createPlan(any()))
			.thenReturn(PlanningResult.success("hermes", null, plan));
		PlanApprovalRequest approval = new PlanApprovalRequest("approval-1", "task-1", plan,
			"hash", NOW);
		approval.approve("user-1", NOW);
		when(approvalService.create(any(), any())).thenReturn(approval);
		when(approvalService.get("approval-1")).thenReturn(approval);
		return service.createTask(new CreateTaskRequest("task-1", "desc", "goal", "hermes",
			"project-a", "workspace-1", mode));
	}

	private void succeedRun(Plan plan) {
		PlanRun run = new PlanRun("run-1", "approval-1", plan, List.of(), NOW);
		run.markSuccess(NOW);
		when(planRunRepository.findRunIdByApproval("approval-1")).thenReturn("run-1");
		when(planRunRepository.get("run-1")).thenReturn(run);
	}

	/** 场景 1：READ_ONLY PlanRun SUCCESS → Task SUCCESS（原语义保持）。 */
	@Test
	void readOnlyPlanRunSuccessMarksTaskSuccess() {
		TaskRecord task = createApprovedTask(RO_PLAN, ExecutionMode.READ_ONLY);
		succeedRun(RO_PLAN);

		Optional<TaskRecord> refreshed = service.getTask(task.getTaskId());

		assertEquals(TaskStatus.SUCCESS, refreshed.orElseThrow().getStatus(),
			"READ_ONLY run SUCCESS 应直接 Task SUCCESS");
	}

	/** 场景 2：READ_WRITE + requiresWorkspaceChange PlanRun SUCCESS + 无 pipeline → Task NOT SUCCESS。 */
	@Test
	void readWritePlanRunSuccessWithoutPipelineDoesNotMarkTaskSuccess() {
		TaskRecord task = createApprovedTask(RW_PLAN, ExecutionMode.READ_WRITE);
		succeedRun(RW_PLAN);
		when(deliveryPipelineService.get(task.getTaskId())).thenReturn(null);

		Optional<TaskRecord> refreshed = service.getTask(task.getTaskId());

		assertNotEquals(TaskStatus.SUCCESS, refreshed.orElseThrow().getStatus(),
			"READ_WRITE delivery-bound run SUCCESS 但无 pipeline 时不得 Task SUCCESS");
	}

	/** 场景 5：READ_WRITE + DeliveryPipeline COMPLETE → Task SUCCESS。 */
	@Test
	void readWriteDeliveryCompleteMarksTaskSuccess() {
		TaskRecord task = createApprovedTask(RW_PLAN, ExecutionMode.READ_WRITE);
		succeedRun(RW_PLAN);
		DeliveryPipeline pipeline = new DeliveryPipeline(task.getTaskId(), NOW);
		pipeline.bindChangeSet("change-1");
		pipeline.markComplete();
		when(deliveryPipelineService.get(task.getTaskId())).thenReturn(pipeline);

		Optional<TaskRecord> refreshed = service.getTask(task.getTaskId());

		assertEquals(TaskStatus.SUCCESS, refreshed.orElseThrow().getStatus(),
			"READ_WRITE Delivery COMPLETE 才允许 Task SUCCESS");
	}

	/** 场景 6：READ_WRITE + DeliveryPipeline FAILED → Task 不得 SUCCESS。 */
	@Test
	void readWriteDeliveryFailedDoesNotMarkTaskSuccess() {
		TaskRecord task = createApprovedTask(RW_PLAN, ExecutionMode.READ_WRITE);
		succeedRun(RW_PLAN);
		DeliveryPipeline pipeline = new DeliveryPipeline(task.getTaskId(), NOW);
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE, "validation failed");
		when(deliveryPipelineService.get(task.getTaskId())).thenReturn(pipeline);

		Optional<TaskRecord> refreshed = service.getTask(task.getTaskId());

		assertNotEquals(TaskStatus.SUCCESS, refreshed.orElseThrow().getStatus(),
			"READ_WRITE Delivery FAILED 时 Task 不得假 SUCCESS");
	}

	/** CHANGESET-HANDOFF-FIX-V2：delivery-bound run SUCCESS + Task 保持 RUNNING 时，
	 *  completionHandoff 必须被触发（不依赖状态/runId 变化守卫）。 */
	@Test
	void readWriteDeliveryBoundRunSuccessTriggersHandoffEvenWithoutStateChange() {
		ExecutionCompletionHandoffService handoff = mock(ExecutionCompletionHandoffService.class);
		service.setCompletionHandoff(handoff);
		TaskRecord task = createApprovedTask(RW_PLAN, ExecutionMode.READ_WRITE);
		succeedRun(RW_PLAN);
		when(deliveryPipelineService.get(task.getTaskId())).thenReturn(null);

		Optional<TaskRecord> refreshed = service.getTask(task.getTaskId());

		assertNotEquals(TaskStatus.SUCCESS, refreshed.orElseThrow().getStatus(),
			"READ_WRITE delivery-bound run SUCCESS 后 Task 不得 SUCCESS");
		verify(handoff, times(1)).project(task.getTaskId(), "run-1");
	}

	/** CHANGESET-HANDOFF-FIX-V2：重复 refresh 每次都会触发 handoff；
	 *  重复 ChangeSet 由 project() 内部按 executionId/workspaceId 查重避免。 */
	@Test
	void repeatedRefreshTriggersHandoffEachTimeButProjectIsIdempotent() {
		ExecutionCompletionHandoffService handoff = mock(ExecutionCompletionHandoffService.class);
		service.setCompletionHandoff(handoff);
		TaskRecord task = createApprovedTask(RW_PLAN, ExecutionMode.READ_WRITE);
		succeedRun(RW_PLAN);
		when(deliveryPipelineService.get(task.getTaskId())).thenReturn(null);

		service.getTask(task.getTaskId());
		service.getTask(task.getTaskId());
		service.getTask(task.getTaskId());

		verify(handoff, times(3)).project(task.getTaskId(), "run-1");
	}
}

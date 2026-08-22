package com.aidevos.orchestrator.recovery;

import java.time.Instant;
import java.util.List;

import com.aidevos.orchestrator.audit.AuditService;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryPipelineService;
import com.aidevos.orchestrator.execution.workspace.ExecutionWorkspacePromotionService;
import com.aidevos.orchestrator.plan.approval.PlanApprovalService;
import com.aidevos.orchestrator.qualitygate.QualityGateService;
import com.aidevos.orchestrator.remote.RemotePushApprovalService;
import com.aidevos.orchestrator.recovery.RecoveryAttempt.AttemptStatus;
import com.aidevos.orchestrator.recovery.projection.ActionCatalog;
import com.aidevos.orchestrator.recovery.projection.AllowedAction;
import com.aidevos.orchestrator.recovery.projection.ProgressEvidence;
import com.aidevos.orchestrator.recovery.projection.ProgressState;
import com.aidevos.orchestrator.recovery.projection.RecoveryActionType;
import com.aidevos.orchestrator.recovery.projection.RecoveryPoint;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjection;
import com.aidevos.orchestrator.recovery.projection.RecoveryProjectionService;
import com.aidevos.orchestrator.recovery.projection.Stage;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * V1-C targeted tests：RecoveryActionDispatcher 唯一路由层 + 关键回归。
 *
 * 重点验证：PUSH_TIMEOUT -> RETRY_PUSH -> fresh approval -> WAITING_HUMAN
 * 而不是 PUSH_TIMEOUT -> 直接 push。
 */
class RecoveryActionDispatcherTest {

	private static final String TASK_ID = "task-1";

	private final RecoveryProjectionService projectionService =
		mock(RecoveryProjectionService.class);
	private final RecoveryCoordinator recoveryCoordinator = mock(RecoveryCoordinator.class);
	private final DeliveryPipelineService deliveryPipelineService =
		mock(DeliveryPipelineService.class);
	private final RemotePushApprovalService remotePushApprovalService =
		mock(RemotePushApprovalService.class);
	private final QualityGateService qualityGateService = mock(QualityGateService.class);
	private final TaskCenterService taskCenterService = mock(TaskCenterService.class);
	private final AuditService auditService = mock(AuditService.class);
	private final ChangeService changeService = mock(ChangeService.class);
	private final PlanApprovalService planApprovalService = mock(PlanApprovalService.class);
	private final ExecutionWorkspacePromotionService promotionService =
		mock(ExecutionWorkspacePromotionService.class);

	private RecoveryActionDispatcher dispatcher;

	@BeforeEach
	void setUp() {
		dispatcher = new RecoveryActionDispatcher(projectionService, recoveryCoordinator,
			deliveryPipelineService, remotePushApprovalService, qualityGateService,
			taskCenterService, auditService, new ActionCatalog(), changeService,
			planApprovalService, promotionService);
	}

	// ==================== fixtures ====================

	private RecoveryProjection projection(ProgressState state, Stage stage,
			List<AllowedAction> actions) {
		return RecoveryProjection.of(TASK_ID, stage, state, null, actions,
			ProgressEvidence.of(Instant.now(), Instant.now(), null, null, 0, 0,
				state.name(), null),
			new RecoveryPoint(stage, stage, List.of(), List.of()));
	}

	private AllowedAction allowed(RecoveryActionType type, boolean enabled) {
		ActionCatalog.ActionSpec spec = new ActionCatalog().spec(type);
		return new AllowedAction(type, enabled, "test reason", spec.requiresApproval(),
			spec.destructive(), spec.implemented());
	}

	private RecoveryAttempt attempt(AttemptStatus status, String reason) {
		return new RecoveryAttempt("recovery-1", TASK_ID, "fp", RecoveryAction.RETRY_DELIVERY,
			TASK_ID, 1, 1, true, status, Instant.now().minusSeconds(10), Instant.now(),
			status.name(), reason, 0);
	}

	// ==================== 1. disabledActionRejectedBeforeAuthorityCall ====================

	@Test
	void disabledActionRejectedBeforeAuthorityCall() {
		RecoveryProjection before = projection(ProgressState.RUNNING, Stage.CI,
			List.of(allowed(RecoveryActionType.REFRESH, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertFalse(result.accepted(), "action 不在 allowedActions -> reject");
		assertFalse(result.executed());
		assertTrue(result.message().contains("not allowed"),
			result.message());
		verifyNoInteractions(recoveryCoordinator, remotePushApprovalService, qualityGateService);
	}

	// ==================== 2. unimplementedActionRejectedFailClosed ====================

	@Test
	void unimplementedActionRejectedFailClosed() {
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.COMMIT,
			List.of(allowed(RecoveryActionType.RETRY_COMMIT, false),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_COMMIT);

		assertFalse(result.accepted());
		assertFalse(result.executed());
		assertTrue(result.message().contains("not implemented"), result.message());
		verifyNoInteractions(recoveryCoordinator);
	}

	// ==================== 3. staleActionRejectedAgainstLatestProjection ====================

	@Test
	void staleActionRejectedAgainstLatestProjection() {
		// 页面可能还停留在旧 FAILED 状态（看到 RETRY_PUSH），但最新投影已是 WAITING_HUMAN
		RecoveryProjection latest = projection(ProgressState.WAITING_HUMAN, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.APPROVE, true),
				allowed(RecoveryActionType.REJECT, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(latest);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertFalse(result.accepted(), "stale action 必须基于最新投影拒绝");
		assertFalse(result.executed());
		verifyNoInteractions(recoveryCoordinator);
	}

	// ==================== 4. retryPushUsesDeliveryAuthorityNotGitDirectly ====================

	@Test
	void retryPushUsesDeliveryAuthorityNotGitDirectly() {
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.RETRY_PUSH, true),
				allowed(RecoveryActionType.RESUME, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		RecoveryProjection after = projection(ProgressState.WAITING_HUMAN, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.APPROVE, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before, after);
		when(recoveryCoordinator.executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY))
			.thenReturn(attempt(AttemptStatus.SUCCEEDED, "Delivery resumed (stage=WAITING_REMOTE_PUSH_APPROVAL)"));

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertTrue(result.accepted());
		assertTrue(result.executed());
		// 路由到 Delivery 恢复 authority（RecoveryCoordinator -> resumeFromFailure），绝不是 git push
		verify(recoveryCoordinator).executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY);
		assertTrue(result.authority().contains("resumeFromFailure"),
			"RETRY_PUSH 必须经 Delivery authority 恢复: " + result.authority());
		assertEquals(ProgressState.FAILED_RECOVERABLE, result.before().progressState());
		assertEquals(ProgressState.WAITING_HUMAN, result.after().progressState(),
			"PUSH_TIMEOUT -> RETRY_PUSH 后应回到 fresh approval 等待态，而不是直接 push");
	}

	// ==================== 5. retryPushRequiresFreshApprovalAndPreservesCommit ====================

	@Test
	void retryPushRequiresFreshApprovalAndPreservesCommit() {
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.RETRY_PUSH, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		// after：新审批 PENDING -> WAITING_HUMAN；completedStages 保留 COMMIT（不重跑）
		RecoveryProjection after = RecoveryProjection.of(TASK_ID, Stage.REMOTE_PUSH,
			ProgressState.WAITING_HUMAN, null,
			List.of(allowed(RecoveryActionType.APPROVE, true)),
			ProgressEvidence.of(Instant.now(), Instant.now(), null, null, 1, 1,
				"REMOTE_PUSH_APPROVAL_PENDING", null),
			new RecoveryPoint(Stage.REMOTE_PUSH, Stage.REMOTE_PUSH,
				List.of(Stage.CHANGE, Stage.VALIDATION, Stage.QUALITY_GATE, Stage.COMMIT),
				List.of()));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before, after);
		when(recoveryCoordinator.executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY))
			.thenReturn(attempt(AttemptStatus.SUCCEEDED,
				"Delivery resumed (stage=WAITING_REMOTE_PUSH_APPROVAL)"));

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertTrue(result.executed());
		// fresh approval 语义：回到 WAITING_HUMAN（新审批待批），不是直接 push 成功
		assertEquals(ProgressState.WAITING_HUMAN, result.after().progressState());
		assertEquals("REMOTE_PUSH_APPROVAL_PENDING",
			result.after().progressEvidence().externalState());
		// 已持久化成功实体 preserved：commit 不在 willRerun 中
		assertTrue(result.after().recoveryPoint().completedStages().contains(Stage.COMMIT));
		assertFalse(result.after().recoveryPoint().willRerunStages().contains(Stage.COMMIT),
			"Coding/Validation/QualityGate/Commit 不重跑");
		verify(recoveryCoordinator).executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY);
	}

	// ==================== 6. approveRemotePushRoutesToRemotePushAuthority ====================

	@Test
	void approveRemotePushRoutesToRemotePushAuthority() {
		RecoveryProjection before = projection(ProgressState.WAITING_HUMAN, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.APPROVE, true),
				allowed(RecoveryActionType.REJECT, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		DeliveryPipeline pipeline = new DeliveryPipeline(TASK_ID, Instant.now());
		pipeline.bindApproval("app-1");
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.APPROVE);

		assertTrue(result.accepted() && result.executed());
		verify(remotePushApprovalService).approve("app-1");
		verify(qualityGateService, never()).approve(anyString(), anyString(), anyString());
	}

	// ==================== 7. approveQualityGateRoutesToQualityGateAuthority ====================

	@Test
	void approveQualityGateRoutesToQualityGateAuthority() {
		RecoveryProjection before = projection(ProgressState.WAITING_HUMAN, Stage.QUALITY_GATE,
			List.of(allowed(RecoveryActionType.APPROVE, true),
				allowed(RecoveryActionType.REJECT, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		DeliveryPipeline pipeline = new DeliveryPipeline(TASK_ID, Instant.now());
		pipeline.bindQualityGate("g-1");
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);
		when(deliveryPipelineService.get(TASK_ID)).thenReturn(pipeline);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.APPROVE);

		assertTrue(result.accepted() && result.executed());
		verify(qualityGateService).approve("g-1", "USER", "Approved via recovery dispatcher");
		verify(remotePushApprovalService, never()).approve(anyString());
	}

	// ==================== 8. repeatedRetryDoesNotDuplicateRecovery ====================

	@Test
	void repeatedRetryDoesNotDuplicateRecovery() {
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.RETRY_PUSH, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);
		// 第一次：recovery 执行成功；第二次：authority 的 hasRunning 并发保护拒绝（返回 null）
		when(recoveryCoordinator.executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY))
			.thenReturn(attempt(AttemptStatus.SUCCEEDED, "ok"), null);

		ActionExecutionResult first = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);
		ActionExecutionResult second = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertTrue(first.executed());
		assertFalse(second.executed(), "重复点击不得创建第二条并行 recovery");
		assertTrue(second.message().contains("already running"), second.message());
		verify(recoveryCoordinator, times(2)).executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY);
	}

	// ==================== 9. exhaustedBudgetDisablesRetryAction ====================

	@Test
	void exhaustedBudgetDisablesRetryAction() {
		// projection 层已禁用 RETRY_PUSH（预算耗尽）-> Dispatcher 拒绝
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.RETRY_PUSH, false),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before);

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RETRY_PUSH);

		assertFalse(result.accepted());
		assertTrue(result.message().contains("disabled"), result.message());
		verifyNoInteractions(recoveryCoordinator);
	}

	// ==================== 10. actionResultReturnsUpdatedProjection ====================

	@Test
	void actionResultReturnsUpdatedProjection() {
		RecoveryProjection before = projection(ProgressState.FAILED_RECOVERABLE, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.RESUME, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		RecoveryProjection after = projection(ProgressState.WAITING_HUMAN, Stage.REMOTE_PUSH,
			List.of(allowed(RecoveryActionType.APPROVE, true),
				allowed(RecoveryActionType.VIEW_DETAILS, true)));
		when(projectionService.getProjection(TASK_ID)).thenReturn(before, after);
		when(recoveryCoordinator.executeExplicit(TASK_ID, RecoveryAction.RETRY_DELIVERY))
			.thenReturn(attempt(AttemptStatus.SUCCEEDED, "Delivery resumed"));

		ActionExecutionResult result = dispatcher.execute(TASK_ID, RecoveryActionType.RESUME);

		assertTrue(result.accepted() && result.executed());
		assertEquals(before, result.before());
		assertEquals(after, result.after());
		assertNotSame(result.before(), result.after());
		assertEquals(ProgressState.WAITING_HUMAN, result.after().progressState(),
			"UI 直接用 after projection 更新页面，无需猜下一状态");
		assertFalse(result.authority().isBlank());
		assertNull(result.correlationId(), "无现有 correlation 能力，不硬造");
	}
}

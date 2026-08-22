	package com.aidevos.orchestrator.recovery.projection;

import java.util.List;
import java.util.Map;

import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.delivery.DeliveryStage;
import org.springframework.stereotype.Component;

/**
 * 统一 Stage Catalog（V1-A 占位契约）。
 *
 * 每个 Stage 的元数据回答：
 * - 正常运行状态 / 正常等待状态 / 成功状态
 * - recoverable failure / terminal(human-required) failure
 * - 默认 Allowed Actions
 * - Recovery Point 语义（resume 时重跑什么、不重跑什么）
 *
 * 不是新状态机：Stage <-> DeliveryStage 的映射只是投影命名空间，
 * 状态推进仍由既有状态机（DeliveryPipelineService 等）负责。
 */
@Component
public record StageCatalog() {

	/** 每个 Stage 的契约元数据。 */
	public record StageMetadata(
			ProgressState runningState,
			ProgressState waitingState,
			ProgressState successState,
			DeliveryFailureClass recoverableFailure,
			DeliveryFailureClass terminalFailure,
			List<RecoveryActionType> defaultActions,
			String resumeSemantics) {
	}

	private static final List<RecoveryActionType> PASSIVE =
		List.of(RecoveryActionType.WAIT, RecoveryActionType.REFRESH,
			RecoveryActionType.VIEW_DETAILS, RecoveryActionType.CANCEL);
	private static final List<RecoveryActionType> HUMAN_GATE =
		List.of(RecoveryActionType.APPROVE, RecoveryActionType.REJECT,
			RecoveryActionType.REFRESH, RecoveryActionType.VIEW_DETAILS,
			RecoveryActionType.CANCEL);
	private static final List<RecoveryActionType> EXTERNAL_WAIT =
		List.of(RecoveryActionType.WAIT, RecoveryActionType.REFRESH,
			RecoveryActionType.VIEW_DETAILS, RecoveryActionType.CANCEL);

	/** DeliveryStage -> 统一 Stage 映射。 */
	public Stage fromDeliveryStage(DeliveryStage stage) {
		if (stage == null) {
			return null;
		}
		return switch (stage) {
			case CHANGE_READY -> Stage.CHANGE;
			case VALIDATING -> Stage.VALIDATION;
			case QUALITY_GATE -> Stage.QUALITY_GATE;
			case COMMITTING -> Stage.COMMIT;
			case WAITING_REMOTE_PUSH_APPROVAL, PUSHING -> Stage.REMOTE_PUSH;
			case CREATING_PR -> Stage.PULL_REQUEST;
			case CI_CHECKING -> Stage.CI;
			case DELIVERY_COMPLETE -> Stage.COMPLETE;
			case WAITING_APPROVAL, FAILED -> null; // 需要结合 bindings / diagnosis 推导
		};
	}

	/** 统一 Stage -> DeliveryStage（无等价阶段返回 null）。 */
	public DeliveryStage toDeliveryStage(Stage stage) {
		if (stage == null) {
			return null;
		}
		return switch (stage) {
			case CHANGE -> DeliveryStage.CHANGE_READY;
			case VALIDATION -> DeliveryStage.VALIDATING;
			case QUALITY_GATE -> DeliveryStage.QUALITY_GATE;
			case COMMIT -> DeliveryStage.COMMITTING;
			case REMOTE_PUSH -> DeliveryStage.PUSHING;
			case PULL_REQUEST -> DeliveryStage.CREATING_PR;
			case CI -> DeliveryStage.CI_CHECKING;
			case COMPLETE -> DeliveryStage.DELIVERY_COMPLETE;
			default -> null; // 前置阶段没有 DeliveryStage 等价
		};
	}

	/** Stage 契约表（V1-A 占位：语义先行，handler 后置）。 */
	public StageMetadata metadata(Stage stage) {
		return METADATA.get(stage);
	}

	private static final Map<Stage, StageMetadata> METADATA = Map.ofEntries(
		Map.entry(Stage.PLANNING, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			PASSIVE, "Re-plan 只重跑 PLANNING 本身；已批准/已完成的计划不重跑")),
		Map.entry(Stage.PLAN_APPROVAL, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			HUMAN_GATE, "审批消费后继续 WORKSPACE_PREPARATION；审批拒绝则停止")),
		Map.entry(Stage.WORKSPACE_PREPARATION, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			PASSIVE, "工作区复用已就绪部分，不重复克隆/创建")),
		Map.entry(Stage.CODE_GENERATION, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			PASSIVE, "Coding 只重跑未执行步骤；已产出代码不重复生成")),
		Map.entry(Stage.EXECUTION, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			PASSIVE, "Execution retry 有 budget（RecoveryPolicy），只重跑失败 attempt")),
		Map.entry(Stage.REVIEW, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			HUMAN_GATE, "Review 决策后进入 PROMOTION；已审查内容不重审")),
		Map.entry(Stage.PROMOTION, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.FATAL,
			PASSIVE, "PROMOTED workspace 直接复用，不重新 promote")),
		Map.entry(Stage.CHANGE, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			HUMAN_GATE, "已产出的 ChangeSet 复用（不重新 diff）；Review 审批后进入 VALIDATION")),
		Map.entry(Stage.VALIDATION, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			PASSIVE, "VALIDATION retry 只重跑 VALIDATION；ChangeSet/workspace 不重跑")),
		Map.entry(Stage.QUALITY_GATE, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			HUMAN_GATE, "Quality gate 审批后进入 COMMIT；gate 之前的验证不重跑")),
		Map.entry(Stage.COMMIT, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_SYSTEM, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			PASSIVE, "COMMIT retry 只重跑 COMMIT；不重复 commit 已提交内容")),
		Map.entry(Stage.REMOTE_PUSH, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_HUMAN, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			EXTERNAL_WAIT, "PUSH retry 只重跑 REMOTE_PUSH；commit/validation/change 全部复用，" +
				"push 成功则直接进入 PR 阶段")),
		Map.entry(Stage.PULL_REQUEST, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_EXTERNAL, ProgressState.RUNNING,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			EXTERNAL_WAIT, "PR retry 只重跑 PULL_REQUEST；已 push 的 branch 不重推")),
		Map.entry(Stage.CI, new StageMetadata(ProgressState.RUNNING,
			ProgressState.WAITING_EXTERNAL, ProgressState.COMPLETED,
			DeliveryFailureClass.RECOVERABLE, DeliveryFailureClass.HUMAN_REQUIRED,
			EXTERNAL_WAIT, "CI recheck 只重查/重跑 CI；push/commit/PR 不重跑，CI SUCCESS 即完成")),
		Map.entry(Stage.COMPLETE, new StageMetadata(ProgressState.COMPLETED,
			ProgressState.COMPLETED, ProgressState.COMPLETED,
			null, null,
			List.of(), "终态：无恢复动作，无 re-run")));
}

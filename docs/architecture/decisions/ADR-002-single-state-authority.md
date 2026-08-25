# ADR-002 — Single State Authority

- 日期：2026-08-25
- 状态：ACCEPTED

## 决策

每个状态实体只有一个 Authority（写入者）：

| 实体 | Authority |
|---|---|
| TaskRecord | TaskCenterService |
| PlanRun/StepRun/StepAttempt | PlanScheduler |
| ExecutionRecord | ExecutionEngine |
| ExecutionWorkspace | ExecutionWorkspaceService |
| 审批 | PlanApprovalService（+ HUMAN_GATE/QualityGate 共用 HumanApproval 存储） |
| Failure/Recovery | FailureDiagnosis → RecoveryProjection → RecoveryActionDispatcher → RecoveryCoordinator |

其他模块需要改变状态时必须调用 Authority 的领域方法；禁止旁路写入、
第二状态事实（AgentSession/TaskPool/Graph 状态已删除）。

## 后果

- markTaskProgress / finalizeOutcome / finalizeGraphOutcome 等旁路写入已删除。
- 静态证明：TaskRecord mark* 仅在 TaskCenterService；ExecutionRecord save 仅在 ExecutionEngine。

## 关联

- docs/architecture/state-and-authority-model.md

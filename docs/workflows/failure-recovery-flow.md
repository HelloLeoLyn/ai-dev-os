# 失败与恢复闭环（Failure and Recovery Loop）

## 闭环

```
Failure
→ ExecutionRecord（ExecutionEngine 记录 errorCode/failureClass/exceptionType）
→ FailureDiagnosis（FailureDiagnosisService 生成 Blocker）
→ RecoveryProjection（RecoveryProjectionService 投影允许动作）
→ RecoveryActionDispatcher（fail-closed：未实现动作 disabled）
→ RecoveryCoordinator（决策 RETRY / RESUME / REPLAN / CANCEL）
→ SUCCESS 或 FAILED_TERMINAL
```

执行失败的 canonical RETRY 主链：

```
RecoveryActionDispatcher
→ RecoveryCoordinator
→ TaskCenterService.retryExecution(taskId)
→ PlanScheduler.decideIntervention(planRunId, "RETRY", ...)
→ JobService / JobWorker
→ ExecutionEngine
```

RETRY 不再从 `Job.taskSnapshot` 解析旧 `TaskDefinition`，也不由 Recovery 层直接
调用 `ExecutionEngine`。它复用原 TaskRecord、Plan、CONSUMED Approval、PlanRun、
READY ExecutionWorkspace 和成功 StepRun；仅由 PlanScheduler 为失败 StepRun 创建新
StepAttempt，后续 Job、ExecutionAttempt、ExecutionRecord 由 canonical 执行链自然产生。

## 允许动作（ActionCatalog 现状，implemented=false 项如实记录）

- implemented：VIEW_DETAILS / RETRY / REFRESH / CANCEL
- implemented=false（未实现，UI 不显示为可执行）：RETRY_COMMIT / RETRY_PR /
  RECHECK_CI / RETRY_PROMOTION / REPLAN

## 不变式

- REPLAN 必须经 ReplanRequestService + 人工审批（RecoveryCoordinator 受控 REPLAN；
  禁止运行时私自改图——旧 AdaptiveExecutionService 已删除）。
- 恢复从 PlanRun/StepRun/Attempt 状态恢复，无第二会话状态事实。
- RETRY eligibility 由 PlanScheduler 单一提供：PlanRun/失败 StepRun、Approval、
  READY Workspace、execution budget 和并发状态统一判断；Projection 只消费结果。
- 显式 RecoveryAttempt budget 与 Plan execution budget 都必须通过；RecoveryCoordinator
  同步临界区配合 PlanRun coordinator lease，保证并发双击最多产生一个 StepAttempt/Job。
- 薄记录导致 UNKNOWN blocker 误判 FAILED_TERMINAL 是已知问题
  （CLOSED-LOOP-R4，运行时实测）——改善记录完整性为后续任务。

## 状态

- Recovery 层（Projection/Dispatcher/Coordinator）：VERIFIED_TARGETED
  （47+10 测试）。
- 失败闭环运行时验证：曾实测 FAILED_RECOVERABLE + RETRY + CANCEL
  （2026-08-25 实例，in-memory）。

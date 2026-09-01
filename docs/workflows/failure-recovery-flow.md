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

## Provider HTTP 失败分类与恢复

`HttpAiProviderClient` 将脱敏的结构化 HTTP 证据经 `ProviderHttpException` 交给
`StructuredGenerationExecutor`，再由 `FailureDiagnosisService` 和 `RecoveryPolicy`
沿既有失败闭环处理：

| HTTP 响应 | 归一化错误码 | 恢复策略 |
|---|---|---|
| 401 | `PROVIDER_AUTHENTICATION_FAILED` | 人工介入，不自动重试 |
| 403（明确 invalid/revoked credential 证据） | `PROVIDER_AUTHENTICATION_FAILED` | 人工介入，不自动重试 |
| 403（其他访问拒绝） | `PROVIDER_ACCESS_DENIED` | 人工介入，不自动重试 |
| 407 | `PROXY_AUTHENTICATION_FAILED` | 人工介入，不自动重试 |
| 429 | `RATE_LIMITED` | 受 execution/recovery budget 约束的有限重试 |
| 5xx | `TEMPORARY_PROVIDER_FAILURE` | 受 execution/recovery budget 约束的有限重试 |

403 不按 URL、普通 message 关键字或账户/模型/WAF 细类猜测；只有结构化 error
code/type 中明确的无效或吊销凭据证据才覆盖默认的访问拒绝分类。原始响应 body 和
请求凭据不进入异常、ExecutionRecord 或日志；非 JSON body 仅记录固定摘要。

## Analysis 最终答案失败

READ_ONLY `project-analysis` 的 Provider/CLI 即使以 exit code 0 结束，只要最终响应未通过
统一 Analysis Schema 校验，Executor 就以 `AI_FINAL_ANSWER_REQUIRED` 失败并拒绝生成
`analysis-result.json`。该错误进入既有 FailureDiagnosis → RecoveryPolicy 主链，投影为
`HUMAN_INTERVENTION`：不自动重试、不触发 AI repair、不启动隐式工具循环；只有显式人工
决定后才可沿现有恢复 Authority 继续。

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

## Current Blocker 权威投影

Tasks 列表、Task 详情与 Execution 页面统一读取
`GET /api/tasks/{taskId}/recovery-projection`，不得再从 Task、PlanRun、Approval 或
ExecutionRecord 在前端分别推算。响应直接输出 `currentStage/currentStatus/blockerCode/`
`category/sanitizedSummary/exceptionType/rootCause/recoveryMode/allowedActions`；动作继续由
ActionCatalog fail-closed。

`RecoveryMode` 仅为只读能力投影：运行中/外部等待为 WAIT，审批等待为 APPROVAL，当前
Authority 真正支持的恢复动作存在时为 RETRY，无安全动作时为 MANUAL，终态或数据库/
基础设施失败为 STOP，成功为 NONE。数据库/基础设施失败禁用所有恢复执行动作，不触发
AI repair。Blocker 构造边界统一清除 Credential、Authorization、Proxy-Authorization、
URI userinfo 与 Provider 原始响应文本；不回写历史数据。

终态动作由投影构造边界统一收口：`FAILED_TERMINAL` 只返回 `VIEW_DETAILS` 与
`REFRESH`；`COMPLETED` 不得包含 enabled 的状态变更动作。`lastProgressAt` 只接受当前
阶段真实持久化的实体更新时间、Provider poll 时间或 Execution heartbeat；没有证据时为
null。`occurredAt` 只接受真实持久化失败事件时间，诊断生成时间不得替代。`generatedAt`
仅表示本次投影生成时间。

Task 列表、Task 详情、Timeline 取证和 Recovery Projection 的 GET 链只允许调用
`TaskCenterService.getTaskReadOnly/listTasks`，禁止借查询触发 Task 状态收敛、handoff 或
repository save。状态收敛保留在写侧 Authority，且相同 status/error/planRunId 的重复通知
必须幂等，不更新 `TaskRecord.updatedAt`。

## 状态

- Recovery 层（Projection/Dispatcher/Coordinator）：VERIFIED_TARGETED
  （47+10 测试）。
- 失败闭环运行时验证：曾实测 FAILED_RECOVERABLE + RETRY + CANCEL
  （2026-08-25 实例，in-memory）。

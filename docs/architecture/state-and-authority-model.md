# 状态与 Authority 模型（State and Authority Model）

每个状态只有一个 Authority（写入者）。其他模块需要改变状态时，必须调用
该 Authority 的领域方法；禁止旁路写入（ADR-002）。

## 1. Authority 表

| 状态实体 | 唯一写入者 | 主要写入方法 | 说明 |
|---|---|---|---|
| TaskRecord | `TaskCenterService` | createTask / approve / reject / cancel / refresh 投影（markPlanning/markFailed/markRunning/markCancelled/markRejected/markApproved/markSuccess） | 终态：SUCCESS / FAILED / REJECTED / CANCELLED |
| PlanRun / StepRun / StepAttempt | `PlanScheduler` | start / reconcile / retryEligibility / decideIntervention / advance / fail | RETRY eligibility 与 StepAttempt 创建的唯一 Authority；终态：SUCCESS / FAILED / REPLAN_REQUIRED / NEEDS_INTERVENTION |
| ExecutionRecord | `ExecutionEngine` | execute / executeDeterministic / executeToolStep（main 仅 3 个 save 点） | AI_STEP / deterministic / TOOL_STEP |
| ExecutionWorkspace | `ExecutionWorkspaceService` | prepare / markCompleted / markFailed | READY / COMPLETED / FAILED |
| 审批（Plan/HUMAN_GATE/Tool/QualityGate/Recovery） | `PlanApprovalService` + 各领域服务（共用 `human.HumanApproval` 存储） | approve / reject | PENDING / APPROVED / REJECTED |
| Project.deliveryMode | `ProjectService` | createProject / updateProject | 唯一取值：LOCAL_ONLY / REMOTE_REQUIRED；默认 LOCAL_ONLY（V32 migration 回填），禁止按 git origin 自动推断；REMOTE_REQUIRED 仅允许用户显式选择 |
| ChangeSet | `ChangeService` | create / startReview / approve / reject | 见 review-promote-delivery-flow.md |
| DeliveryPipeline | `DeliveryPipelineService` | advance（poll） | COMPLETE / FAILED / RUNNING |
| ExecutionWorkspacePromotion | `ExecutionWorkspacePromotionService` | promote | ensureSameRepository + baseRevision diff 守护 |
| 恢复决策 | `RecoveryCoordinator` | diagnose → budget → 调用领域 Authority | RETRY 经 TaskCenterService 桥接到 PlanScheduler；不解析 Job snapshot、不直接执行 TaskDefinition |
| AgentSession / TaskPool / Goal / Optimization | — | — | **已删除**（Phase 1A） |

## 2. 静态证明（Phase 1A 最终代码）

- `ExecutionRecord` 业务写入：main 中 `executionRecordManager.save` 仅存在于
  `ExecutionEngine`（3 处）。
- `TaskRecord` 状态写入：main 中 `task.mark*` 仅存在于 `TaskCenterService`。
- 执行入口：HTTP POST 仅 TaskController（canonical）与 PlanRunController
  （HUMAN_GATE 审批）；无任何 graph/collab/runtime/orchestrator 执行入口。
- Execution RETRY 唯一路由：RecoveryActionDispatcher → RecoveryCoordinator →
  TaskCenterService.retryExecution → PlanScheduler.decideIntervention(RETRY) →
  JobService/JobWorker → ExecutionEngine。原 Plan/Approval/PlanRun/Workspace/成功 StepRun
  均复用，TaskRecord 不做 FAILED→RUNNING 状态转换。

## 3. 当前未闭环项（如实记录，禁止写成已完成）

### P0
1. **StructuredGeneration 真实 Provider 401**：DEEPSEEK_API_KEY 存在但仍 401；
   HTTP 轨从未真实成功。状态：BLOCKED。
2. **PostgreSQL 模式 HUMAN_GATE/QualityGate 真实写入未运行时验证**：审批记录由
   `repository_documents`（V1 migration）承载（PostgresHumanApprovalRepository 走
   PostgresDocumentStore，upsert 幂等，无需专用表）；真实 JDBC 读写、重启持久化已
   targeted 验证（PostgresRepositoryIntegrationTest.humanApprovalCrudThroughDocumentStore），
   运行实例（in-memory profile）未验证。状态：IMPLEMENTED_NOT_RUNTIME_VERIFIED。
3. **LOCAL_ONLY DeliveryPipeline reconcile → Task SUCCESS** 已通过 PostgreSQL 真实运行时
   验收（task-c7a7c090-bef8-4399-9ef9-79b437280664）：复用既有 SUCCESS Commit，
   Pipeline COMPLETE，远程阶段 SKIPPED 且无远程实体创建。状态：VERIFIED_RUNTIME。
4. **Workflow Timeline 状态组合**：PLAN_APPROVAL 投影 Authority = PlanApprovalRequest
   （按 TaskRecord.approvalId 读取；CONSUMED→COMPLETED / PENDING→WAITING / APPROVED→
   APPROVED / REJECTED→FAILED；PlanRun 仅作一致性证据，审批缺失+PlanRun 存在→
   STATE_INCONSISTENCY）；阶段依赖检测已实现（approval PENDING/缺失 + workspace
   已准备、approval REJECTED + 执行存在、审批 requestId 与 task 不匹配 →
   STATE_INCONSISTENCY）。状态：IMPLEMENTED_NOT_RUNTIME_VERIFIED（运行时验收
   待用户重启后执行）。

### P1
5. ModelRouterService / ModelResolver 尚未单轨化。状态：NOT_IMPLEMENTED（目标 ModelResolver）。
6. Network Probe 与真实 Provider 请求尚未完全同路。状态：NOT_IMPLEMENTED。
7. ProcessTestCommandRunner 尚未统一到 CommandExecutor。状态：NOT_IMPLEMENTED。
8. CI/PR/HTTP_HEALTH 客户端尚未全部统一 NetworkAwareHttpClientFactory。状态：NOT_IMPLEMENTED。

## 4. 模型/Provider Authority（过渡期如实标记）

- 当前事实：`ModelResolver`（registry，deepseek-v4-flash）为 canonical 执行路由；
  `ModelRouterService`（models.yaml 直读，deepseek-chat）仍存在且被部分调用，
  **尚未完成单轨收口**（P1-5）。
- 默认模型硬编码三处（agents.yaml coder.model / ModelRegistryService.seedFrom /
  RealAiValidationSelector.DEFAULT_MODEL）——未统一，如实记录。

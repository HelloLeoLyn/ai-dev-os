# 模块边界（Module Boundaries）

## 1. 模块职责

| 包 | 职责 | 依赖方向 |
|---|---|---|
| `taskcenter` | TaskRecord 生命周期 Authority（create/approve/reject/cancel/refresh 投影） | planner、plan.schedule、approval |
| `plan.schedule` | PlanRun/StepRun 状态机、HUMAN_GATE、重试/干预 | execution、job、approval |
| `job` | 执行队列（JobService/JobWorker）、租约 | execution |
| `execution` | ExecutionEngine（记录唯一写者）、ExecutionRecordManager、FailureClassifier、ExecutionBudget、ToolStepContext/Outcome | executor、tool、workspace |
| `executor` | 执行器路由（ExecutorManager/Registry）、StructuredGeneration、Codex、OpenClaw、Command | modelregistry、network |
| `execution.tool` | 确定性工具（ToolExecutionService/ToolRouter：git/maven/npm/shell/patch.apply/health） | executor.command、execution |
| `execution.workspace` | ExecutionWorkspaceService（唯一 Workspace Authority） | workspace、command |
| `agentcoordinator` | Graph 只读投影（getGraph） | orchestration(只读)、memory |
| `orchestration` | ExecutionGraphBuilder/ExecutionGraph/ExecutionNode（**只读**；执行语义已删） | planner(仅类型) |
| `approval` / `plan.approval` | PlanApprovalService（审批 Authority）、ToolApproval | plan |
| `change` | ChangeSet 生命周期（Review/Promote/Reject） | execution.workspace、delivery |
| `delivery` | DeliveryPipeline（Validation→QualityGate→Commit→Push→PR→CI） | change、ci、commit、remote |
| `recovery` | FailureDiagnosis → RecoveryProjection → RecoveryActionDispatcher → RecoveryCoordinator | execution、plan、approval |
| `repair` | RepairCoordinator（canonical 修复回路） | testagent、change |
| `testagent` | TestAgentService + ProcessTestCommandRunner（**未统一到 CommandExecutor，P1**） | execution |
| `validationplan` | 验证规划（RealAiValidationSelector 默认 disabled，P1） | modelregistry |
| `modelregistry` | ModelRegistryService/ModelResolver（模型单轨目标；ModelRouterService 未并入，P1） | — |
| `network` | NetworkAwareHttpClientFactory/ProxyEnvironmentService/NetworkProbeService | — |
| `human` | HumanApproval（**保留**：HUMAN_GATE/QualityGate 审批存储） | — |
| `observability` | 只读投影（Task/PlanRun/ExecutionRecord/Timeline/Trace/Metrics/Usage） | 全部 canonical Authority |
| `audit` | AuditService（事件流水，只读消费方） | — |
| `timeline` | UnifiedTimeline（只读投影） | audit、execution |

## 2. 禁止跨域

- 调度层（PlanScheduler）不得直写 ExecutionRecord（必须经 ExecutionEngine）。
- 任何模块不得直写 TaskRecord（必须经 TaskCenterService 领域方法）。
- 执行层不得反向依赖 controller。
- Graph/观察/投影模块不得产生执行副作用。

## 3. 已删除模块（不得恢复）

`runtime`、`orchestrator`（自主栈）、`adaptive`、`goal`、`optimization`、
`collaboration` 包及旧 `planner.PlanningService`/`planner.Plan`/`planner.PlanStep`、
旧执行 Controller（/api/orchestrator、/api/runtime、/api/human、/api/goals、
/api/optimization、/api/adaptive、/api/collaboration、/api/plans）。

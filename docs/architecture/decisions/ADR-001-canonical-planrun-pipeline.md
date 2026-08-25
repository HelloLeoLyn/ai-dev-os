# ADR-001 — Canonical PlanRun Pipeline

- 日期：2026-08-25（Phase 1A 收口确认）
- 状态：ACCEPTED

## 背景

曾存在三套 Task 执行管道：PlanRun（canonical）、CollaborationPlan、
ExecutionGraph，均写 ExecutionRecord 与 Task 状态，且执行器路由分叉
（同一 proposal 步骤两套实现）。

## 决策

1. 唯一生产主链 = TaskController → TaskCenterService → PlanScheduler →
   JobService/JobWorker → ExecutionEngine → Executor/Tool → Review/Delivery →
   TaskCenterService terminal state。
2. CollaborationPlan 执行、ExecutionGraphExecutor 执行、AgentRuntime/Session/
   Checkpoint、OrchestratorService/TaskPool、Adaptive/Goal/Optimization/
   Collaboration 旧栈、旧 PlanningService 生态、旧执行 Controller 全部删除。
3. Graph 仅保留只读 GET 投影（ExecutionGraphBuilder），不得执行。
4. 一个 Task 禁止进入第二套执行管道。

## 后果

- ExecutionRecord 业务写者唯一（ExecutionEngine，3 个 save 点）。
- 执行入口唯一（TaskController；HUMAN_GATE 审批经 PlanRunController）。
- 集成测试迁移至 canonical 驱动（CanonicalPipelineFixture）。

## 关联

- docs/architecture/canonical-execution-pipeline.md
- docs/archive/（历史归档约定，仅审计价值，非实施依据）

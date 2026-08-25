# READ_ONLY 流程（Read-Only Flow）

## 触发

Task 执行模式 = READ_ONLY（分析/审计/诊断任务）。

## 流程

1. TaskController.create（executionMode=READ_ONLY）
2. TaskCenterService → PlannerService（HermesPlanner）→ PlanApproval
3. PlanScheduler：READ_ONLY 无需 execution workspace 准备；步骤按依赖推进
4. AI_STEP → ExecutionEngine → StructuredGenerationExecutor/CodexExecutor
5. 无 workspace 变更步骤 → 不生成 ChangeSet（纯只读）
6. PlanRun SUCCESS → TaskCenterService.refresh → Task SUCCESS

## 不变式

- READ_ONLY 不触发 execution workspace 准备（readOnlyRunDoesNotPrepareExecutionWorkspace）。
- READ_ONLY 任务 PlanRun SUCCESS 即 Task SUCCESS（ExecutionMode 解耦，CLOSED-LOOP-FIX-V1）。

## 状态

- 纯 tool READ_ONLY 任务：运行时曾验证（3 个 COMPLETE 成功，2026-08-25 实例）。
- AI 步骤真实链路：BLOCKED（401，见 ai-provider-and-model-routing.md）。

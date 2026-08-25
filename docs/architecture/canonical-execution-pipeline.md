# 唯一执行主链（Canonical Execution Pipeline）

本文件定义 AI Dev OS 唯一的生产执行管道。**禁止**任何第二套执行状态机、
执行入口或旁路管道（见 ADR-001、implementation-rules.md）。

## 1. 管道

```
TaskController (create / approve / reject / cancel)
→ TaskCenterService        （TaskRecord 唯一 Authority；createTask/approve/refresh）
→ PlanScheduler            （PlanRun/StepRun/StepAttempt 状态机；HUMAN_GATE 暂停）
→ JobService / JobWorker   （任务队列 + 执行租约）
→ ExecutionEngine          （ExecutionRecord 唯一写者；AI_STEP / deterministic / TOOL_STEP）
→ Executor / Tool          （StructuredGenerationExecutor / CodexExecutor / OpenClawExecutor / ToolExecutionService）
→ Review / Delivery        （ChangeSet → Review → Promote → Validation → Quality Gate → Commit → Push → PR → CI）
→ TaskCenterService terminal state
```

## 2. 步骤类型（PlanStep.executionType）

| 类型 | 执行路径 | 记录写者 |
|---|---|---|
| AI_STEP | JobWorker → ExecutionEngine → AgentResolver → Executor | ExecutionEngine |
| TOOL_STEP | PlanScheduler → ExecutionEngine.executeToolStep → ToolExecutionService | ExecutionEngine |
| SYSTEM_STEP | PlanScheduler → SystemStepService（仅审计，不写业务记录） | — |
| HUMAN_GATE | PlanScheduler.pauseForHumanGate（等待审批，存 HumanApproval） | PlanApproval 域 |

## 3. 执行器路由

- canonical（AI_STEP）：`ExecutorManager.getExecutorForStep`（outputSchema=
  code-change-proposal → StructuredGenerationExecutor（HTTP）；其余 → CodexExecutor（CLI））
- 工具（TOOL_STEP）：`ToolExecutionService` → `ToolRouter`（patch.apply 等）

## 4. 关键不变式

1. 只有 TaskCenterService 写 TaskRecord 状态。
2. 只有 ExecutionEngine 写业务 ExecutionRecord（main 中 3 个 save 点）。
3. 只有 PlanScheduler 推进 PlanRun/StepRun。
4. TOOL_STEP 记录由 ExecutionEngine.executeToolStep 统一构造并保存（调度层不得直写）。
5. 一个 Task 只能进入一条执行管道；Graph 只读投影不得执行。
6. SYSTEM_STEP 只审计，不写业务记录（RunBookkeepingExecutor 为审计型）。

## 5. 运行时状态

| 环节 | 状态 |
|---|---|
| 主链实现 | VERIFIED_TARGETED（集成测试覆盖全链） |
| 真实 Provider 执行 | IMPLEMENTED_NOT_RUNTIME_VERIFIED（见 ai-provider-and-model-routing.md） |
| Delivery 自动推进 → Task SUCCESS | IMPLEMENTED_NOT_RUNTIME_VERIFIED |

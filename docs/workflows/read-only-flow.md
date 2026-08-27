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
- `project-analysis` AI_STEP 的唯一正式成功产物是 `analysis-result.json`：type=
  `analysis-result`、mediaType=`application/json`。Executor 必须先通过统一的
  `AnalysisPayloadValidator` 严格解析 `schemaVersion/summary/findings/recommendations`，
  才能生成该 Artifact；Planner、ExecutablePlanGuard 和 Scheduler 只消费这一声明契约，
  不保留 `codex-result.txt` 兼容分支。
- 前置确定性 search/fs.read 的 Artifact 内容由 Scheduler 注入 AI 输入。Prompt 明确这些
  证据已经齐备，AI 不得再次请求工具，必须直接返回无 Markdown 包裹、无解释前后缀的
  Analysis JSON。
- CLI/Provider 正常结束不等于分析完成。工具调用请求、DSML、命令文本、普通说明、空内容
  或任何不符合 Analysis Schema 的输出均返回 `AI_FINAL_ANSWER_REQUIRED`，不产生正式
  Artifact，因此 Step/PlanRun/Task 不得假 SUCCESS，bookkeeping 也不得越过失败步骤。

## 状态

- 纯 tool READ_ONLY 任务：运行时曾验证（3 个 COMPLETE 成功，2026-08-25 实例）。
- Analysis final-answer semantic gate：IMPLEMENTED_NOT_RUNTIME_VERIFIED（targeted + 本地
  READ_ONLY E2E 已验证；仍需在真实 Provider 上完成发布前 runtime verification）。

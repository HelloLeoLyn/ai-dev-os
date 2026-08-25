# READ_WRITE 流程（Read-Write Flow）

## 触发

Task 执行模式 = READ_WRITE（修改代码任务）。

## 流程

1. TaskController.create（executionMode=READ_WRITE）
2. 规划 → 审批（Approval 未完成不得进入 Workspace/Code Generation——Gate 由
   TaskCenterService.approve 唯一入口保证：PlanScheduler.start 只在 approve 后调用，
   workspace 准备与步骤执行必然在审批之后；投影层 STATE_INCONSISTENCY 防御检测兜底）
   （PLAN_APPROVAL 投影 Authority = PlanApprovalRequest，PlanRun 不作为完成依据）
3. PlanScheduler 在首个 STEP 前执行 `ExecutionWorkspaceService.ensureReady`
   （失败 fail-closed，任何 step 不得调度）
4. AI_STEP：structured-generation 产出 CodeChangeProposal（outputSchema）
5. TOOL_STEP：patch.apply 消费 proposal（ExecutionEngine.executeToolStep）
6. 步骤全部 SUCCESS → PlanRun SUCCESS → completionHandoff 生成 ChangeSet
   （CHANGESET-HANDOFF-FIX-V2，幂等 + 重入保护）
7. Review → Promote（ExecutionWorkspacePromotionService，ensureSameRepository+diff 守护）
8. Validation → Quality Gate → Commit → Push → PR → CI（DeliveryPipelineService 推进）
9. Delivery COMPLETE → TaskCenterService 投影 Task SUCCESS（delivery-bound 语义）

## 不变式

- delivery-bound：PlanRun SUCCESS 不得直接 Task SUCCESS；必须等 Delivery COMPLETE。
- Delivery FAILED 不得假 SUCCESS（交 Recovery）。
- 真实 Provider 未通（401）→ 本闭环从未在运行时完整成功（BLOCKED，P0-1）。

## 状态

- 集成测试（fixture，fake provider）：VERIFIED_TARGETED。
- 真实运行时全闭环：IMPLEMENTED_NOT_RUNTIME_VERIFIED / BLOCKED。

# Workflow Timeline 串并行规则

Timeline（UnifiedTimeline）是权威实体的**只读投影**，不是执行状态机。

## 规则（强制）

1. Timeline 是权威实体的只读投影，不是执行状态机。
2. 宏观阶段按依赖串行推进（Plan → Approval → Workspace → Code Generation →
   Execution → Review → Promotion → Change → Validation → Quality Gate →
   Commit → Push → PR → CI → Complete）。
3. 阶段内部允许 DAG 受控并行（依赖图内无环）。
4. 并行子步骤必须全部到达汇合 Gate，才能推进主阶段。
5. READ_WRITE 的 Approval 未完成，不得进入 Workspace / Code Generation。
6. Code Generation 失败，不得进入 Execution。
7. Review 未批准，不得 Promotion。
8. Commit 未完成，不得 Push。
9. Push 未完成，不得 PR/CI。
10. 非法状态组合必须投影 `STATE_INCONSISTENCY`，并阻止继续推进。
11. 同一个 Task 禁止进入第二套执行管道。

## 已知投影/状态一致性缺口（WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1 处理后）

实测组合：**Planning=COMPLETED / Plan Approval=NOT_STARTED / Workspace=COMPLETED /
Code Generation=FAILED**。

**根因（已修复）**：该组合是投影映射错误，不是真实业务非法状态——
- PLAN_APPROVAL 的完成条件被错误映射为 `PlanRun.status == SUCCESS`（执行完成）；
  实际 Approval 早已 APPROVED→CONSUMED（PlanScheduler.start 只在
  TaskCenterService.approve 后调用）。
- 修复：PLAN_APPROVAL 的唯一 Authority = **PlanApprovalRequest**（按
  TaskRecord.approvalId 读取；CONSUMED → COMPLETED，PENDING → WAITING_HUMAN，
  APPROVED → APPROVED/ACTIVE，REJECTED → FAILED）。**PlanRun 只作为一致性证据
  （审批缺失 + PlanRun 存在 → STATE_INCONSISTENCY），不作为 Approval Authority，
  不得用下游实体反推上游状态**。
- Workspace=COMPLETED 是 approve 后 READ_WRITE 首步前的合法准备。

**STATE_INCONSISTENCY 机制（防御性，投影层）**：
- 阶段依赖校验：READ_WRITE Workspace 先于 Approval 准备（planRun 缺失）→
  STATE_INCONSISTENCY；execution SUCCESS 但 workspace 非 READY 族 → STATE_INCONSISTENCY。
- 投影行为：progressState=BLOCKED + blocker.code=STATE_INCONSISTENCY +
  明确 conflict 证据；仅允许 VIEW_DETAILS / REFRESH / CANCEL；禁止 Retry/Resume/
  自动继续（RecoveryProjectionService.corruptProjection）。
- 历史非法 Task 不修改数据，仅投影 STATE_INCONSISTENCY 并允许 Cancel。

**阶段内部并行（如实标记）**：**PARALLEL_EXECUTION_NOT_IMPLEMENTED**——当前
没有真实并行实现与验收。V1 只保证宏观阶段依赖与汇合 Gate 的**串行正确性**：
步骤严格按 PlanStep 依赖顺序推进（修改同一 worktree 的步骤串行；
patch.apply/Promotion/Commit/Push 独占单一执行路径）；required 子步骤全部
SUCCESS 后汇合推进，任一 required 失败 → 阶段 FAILED，后续不开始。
**不得声称"无依赖步骤可并发"**——安全并行只能在 canonical
JobWorker/PlanScheduler 内扩展（后续任务）。

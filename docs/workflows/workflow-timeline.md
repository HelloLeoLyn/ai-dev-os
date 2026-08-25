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

## 已知投影/状态一致性缺口

实测出现组合：**Planning=COMPLETED / Plan Approval=NOT_STARTED / Workspace=COMPLETED**
（非法：Approval 未完成但 Workspace 已完成）。

- 状态：BLOCKED（P0-4）
- 后续任务：**WORKFLOW-TIMELINE-DEPENDENCY-AND-PARALLEL-GATE-V1**
  （依赖门校验 + 汇合 Gate + STATE_INCONSISTENCY 投影）

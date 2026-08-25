# 任务生命周期（Task Lifecycle）

## 状态

`TaskRecord.status`（Authority：TaskCenterService）：
DRAFT → PLANNING → APPROVED → RUNNING → SUCCESS / FAILED / REJECTED / CANCELLED
（COMPLETED 为兼容终态；delivery-bound 任务在 Delivery COMPLETE 前保持 RUNNING）。

## 阶段

| 阶段 | 输入 | 输出 | 权威实体 | 唯一写者 | 前置 Gate | 允许动作 | 失败行为 | 恢复点 |
|---|---|---|---|---|---|---|---|---|
| 创建 | CreateTaskRequest | TaskRecord(DRAFT/PLANNING) | Task | TaskCenterService | 无 | create | 失败→FAILED(带原因) | 重建 |
| 规划 | Task | Plan(ApprovalRequest) | Plan | HermesPlanner/PlannerService | 无 | approve/reject | 规划失败→FAILED | 重建 |
| 审批 | ApprovalRequest | APPROVED→CONSUMED | PlanApproval | PlanApprovalService | PLAN 生成 | approve/reject | REJECTED | 重建/修改 |

> PLAN_APPROVAL 阶段完成依据 = 审批 Authority（ApprovalStatus APPROVED/CONSUMED；PlanRun 存在即证明已消费），不得用 PlanRun 执行结果代替。
| 执行 | APPROVED | PlanRun/StepRun 推进 | PlanRun/StepRun | PlanScheduler | Approval 完成 | reconcile/retry | FAILED/NEEDS_INTERVENTION | Recovery |
| 交付 | ChangeSet | Delivery 状态 | ChangeSet/Delivery | ChangeService/DeliveryPipelineService | Review 通过 | promote/reject | FAILED | Recovery |
| 终态 | Delivery COMPLETE | Task SUCCESS | Task | TaskCenterService | Delivery COMPLETE（delivery-bound） | — | — | — |

## 当前实现状态

- 主链各阶段：VERIFIED_TARGETED（集成测试覆盖）。
- Delivery 自动推进 → Task SUCCESS：IMPLEMENTED_NOT_RUNTIME_VERIFIED（P0-3）。

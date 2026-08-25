# Review / Promote / Delivery 流程

## 1. Review（ChangeSet）

- 输入：ChangeSet（execution workspace 变更生成）
- Authority：ChangeService
- 动作：startReview → approve / reject（Reviewer 人工）
- 不变式：Review 未批准，不得 Promotion。

## 2. Promote

- 输入：APPROVED ChangeSet
- 执行：ExecutionWorkspacePromotionService（source workspace ← execution workspace）
- 守护：ensureSameRepository + baseRevision diff 校验
- 不变式：Commit 未完成，不得 Push；Push 未完成，不得 PR/CI。

## 3. Delivery Pipeline（DeliveryPipelineService 轮询推进）

```
Validation → Quality Gate → Commit → Remote Push → Pull Request → CI
```

- Quality Gate：REQUIRE_APPROVAL 时经 HumanApproval 审批（QualityGateService
  approve/reject → PASS/BLOCK → advanceIfExists）。
- CI：CiService + MockCiProvider（测试）/ 真实 CI provider。
- 完成：DeliveryPipeline COMPLETE → TaskCenterService 投影 Task SUCCESS。

## 状态

- 域服务与集成测试：VERIFIED_TARGETED（Change/Commit/PR/CI/CiRepair/Feedback 测试）。
- Delivery 自动推进 → Task SUCCESS 运行时验收：IMPLEMENTED_NOT_RUNTIME_VERIFIED（P0-3）。
- PostgreSQL 模式 QualityGate/HUMAN_GATE 真实写入未运行时验证（P0-2）；审批记录由 repository_documents 承载，JDBC 链路已 targeted 验证。

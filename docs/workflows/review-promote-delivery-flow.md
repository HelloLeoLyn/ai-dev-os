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

- 唯一阶段推进者：`DeliveryPipelineService`。`CommitService` 只负责本地 commit，
  不再隐式创建远程审批。
- Quality Gate：REQUIRE_APPROVAL 时经 HumanApproval 审批（QualityGateService
  approve/reject → PASS/BLOCK → advanceIfExists）。
- CI：CiService + MockCiProvider（测试）/ 真实 CI provider。
- 完成：DeliveryPipeline COMPLETE → TaskCenterService 投影 Task SUCCESS。

## 4. DeliveryMode（阶段边界）

- `Project.deliveryMode` 只有两种取值：`LOCAL_ONLY` / `REMOTE_REQUIRED`。
- DeliveryPipeline 的唯一读取链为 `TaskCenterService.getTask(taskId) →
  TaskRecord.projectId → ProjectService.getProject(projectId) → Project.deliveryMode`；
  任一 Authority 事实缺失均 fail-closed，禁止从 workspace、origin 或 repositoryUrl 推断。
- 旧项目与未显式传值的新项目默认 `LOCAL_ONLY`（V32 migration 回填）。
- `REMOTE_REQUIRED` 必须由用户显式选择；**禁止**根据 git origin 自动推断。

### LOCAL_ONLY

- Commit SUCCESS 后：Remote Push、Pull Request、CI 全部显式 `SKIPPED`，立即
  DELIVERY COMPLETE → Task SUCCESS。
- 不创建远程审批、分支、PR、CI 实体。

### REMOTE_REQUIRED

- Commit SUCCESS 后进入 `WAITING_REMOTE_PUSH_APPROVAL`（REMOTE_PUSH 边界）校验 remote。
- remote 无效：pipeline 停在 WAITING_APPROVAL，reason=`REMOTE_CONFIGURATION_REQUIRED`
  （提示配置 remote origin）；修复配置后 advance 继续，**不重复 Commit**。
- remote 有效：复用现有 Approval → Push → PR → CI 主链。

### Timeline / Recovery 投影

- Delivery 投影合并前置阶段的真实完成事实（completedStages 仅含真实成功实体）。
- Promotion COMPLETED 只认 `ExecutionWorkspace=PROMOTED`、`ChangeSet=COMMITTED` 或
  `CommitRecord=SUCCESS`；普通 ChangeSet、Task SUCCESS 或当前下游阶段均不得反推。
- CommitRecord SUCCESS 永远显示 Commit COMPLETED。
- remote 配置失败投影到 REMOTE_PUSH 阶段，不得归类为 Commit。
- `SKIPPED` 是显式状态（pipeline.skippedStages → RecoveryPoint.skippedStages），
  不得伪装为 COMPLETED 或 NOT_STARTED。

## 状态

- 域服务与集成测试：VERIFIED_TARGETED（Change/Commit/PR/CI/CiRepair/Feedback 测试）。
- DeliveryMode 阶段边界（LOCAL_ONLY 跳过 / REMOTE_REQUIRED 无效 remote 停止与恢复）：
  VERIFIED_TARGETED（DeliveryPipelineServiceTest / RecoveryProjectionServiceTest /
  PostgresMigrationValidationTest）。
- LOCAL_ONLY Delivery reconcile → Pipeline COMPLETE → Task SUCCESS：VERIFIED_RUNTIME
  （PostgreSQL，task-c7a7c090-bef8-4399-9ef9-79b437280664；Commit 未重复，
  Remote Push / Pull Request / CI 均 SKIPPED 且未创建远程实体）。
- PostgreSQL 模式 QualityGate/HUMAN_GATE 真实写入未运行时验证（P0-2）；审批记录由 repository_documents 承载，JDBC 链路已 targeted 验证。

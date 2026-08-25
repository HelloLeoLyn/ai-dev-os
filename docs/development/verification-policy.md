# 验证策略（Verification Policy）

## 状态枚举

| 状态 | 含义 | 使用位置 |
|---|---|---|
| VERIFIED_RUNTIME | 已在运行实例/真实 E2E 验证 | 运行时证据章节 |
| VERIFIED_TARGETED | 仅通过 targeted/集成测试验证 | 验证结果章节 |
| IMPLEMENTED_NOT_RUNTIME_VERIFIED | 已实现，未做真实运行时验收 | 未闭环项章节 |
| BLOCKED | 被依赖/决策阻塞 | 未闭环项章节 |
| NOT_IMPLEMENTED | 未实现 | 未闭环项章节 |

## 规则

1. 禁止把 targeted 测试写成 runtime E2E。
2. 探针/测试/验收必须经过生产入口；mock/stub/curl 成功不算数。
3. 禁止默认跑全量测试；确有必要先询问用户。
4. 标准 FAST 验证集：mvn compile → mvn test-compile → Spring context →
   PlanScheduler → ExecutionEngine → TaskCenterService → Graph 只读 →
   PlanApproval/HUMAN_GATE → RecoveryProjection/Dispatcher → 必要的闭环
   集成测试 → vue-tsc（前端有改动时）→ git diff --check。
5. 删除旧功能时同步删除其专属测试，不为了旧实现保留测试或兼容代码。

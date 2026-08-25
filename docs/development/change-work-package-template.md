# Change Work Package 模板（Codex 开工必读）

Codex/Agent 开工前必须读取模板引用的权威文档（docs/ 下链接），并填写以下字段。

## 模板

```markdown
# Work Package

- 任务名称：
- 业务目标：

## 上下文

- 权威文档：（docs/architecture/*、docs/workflows/* 具体文件）
- 现有可复用模块：（类名 + 位置）
- 真实生产入口：（HTTP 端点 / 调用链）
- 当前调用链：（BEFORE，调用方 → 被调方）

## 分析

- 根因：（问题产生的机制）
- 修改范围：（文件级）
- 明确不做：（防止越界）
- 为什么不新增平行实现：（复用红线回答 3 问）

## 影响

- Authority 影响：（是否触碰 TaskRecord/PlanRun/ExecutionRecord/Workspace/审批）
- 正常闭环影响：（task-lifecycle.md 哪一段）
- 失败闭环影响：（failure-recovery-flow.md 哪一段）
- BEFORE/AFTER：（调用链/状态图）

## 验证

- FAST 验证：（mvn compile / 指定 targeted 测试 / vue-tsc / git diff --check）
- 真实 E2E：（如适用，真实 provider/数据库路径；否则标注
  IMPLEMENTED_NOT_RUNTIME_VERIFIED）

## 收尾

- 删除项和前置条件：（旧实现退出条件）
- 文档更新项：（docs/ 同步哪些文件）
- 停止条件：（何时算完成/何时必须停下报告）
```

## 约束

- 未经过真实 E2E 只能写 IMPLEMENTED_NOT_RUNTIME_VERIFIED。
- 禁止先删除后补能力；禁止平行双活。
- 禁止 commit/push（用户人工执行）。

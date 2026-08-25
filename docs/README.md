# AI Dev OS — 文档中心

本目录是 AI Dev OS 的**唯一权威文档源**（Source of Truth）。所有实现、评审、
Codex Work Package 与架构决策必须与本目录一致；任何与此冲突的旧文档均为
历史资料（见 `docs/archive/`）。

## 文档索引

### 架构（Architecture）
- [系统总览](architecture/system-overview.md) — 产品是什么、边界、运行模式
- [唯一执行主链](architecture/canonical-execution-pipeline.md) — TaskController → TaskCenterService → PlanScheduler → JobWorker → ExecutionEngine → Executor/Tool → Review/Delivery
- [模块边界](architecture/module-boundaries.md) — 各模块职责、依赖方向、复用红线落点
- [状态与 Authority 模型](architecture/state-and-authority-model.md) — 每个状态的唯一写入者
- [AI Provider 与模型路由](architecture/ai-provider-and-model-routing.md) — ModelResolver / Provider 凭据 / 401 现状
- [Workspace 与安全](architecture/workspace-and-security.md) — execution workspace、信任模型、沙箱
- [决策记录（ADR）](architecture/decisions/) — ADR-001 主链 / ADR-002 单一 Authority / ADR-003 先复用后新建 / ADR-004 生产路径验证

### 业务流程（Workflows）
- [任务生命周期](workflows/task-lifecycle.md)
- [READ_ONLY 流程](workflows/read-only-flow.md)
- [READ_WRITE 流程](workflows/read-write-flow.md)
- [Review / Promote / Delivery 流程](workflows/review-promote-delivery-flow.md)
- [失败与恢复闭环](workflows/failure-recovery-flow.md)
- [Workflow Timeline 串并行规则](workflows/workflow-timeline.md)

### 开发（Development）
- [实施红线](development/implementation-rules.md) — 禁止平行实现、Authority 唯一、验收纪律
- [Change Work Package 模板](development/change-work-package-template.md) — Codex 开工必读
- [验证策略](development/verification-policy.md) — FAST targeted / 真实 E2E / 状态枚举
- [文档维护](development/documentation-maintenance.md)

### 运维（Operations）
- [本地启动](operations/local-startup.md)
- [运行时验证](operations/runtime-validation.md)
- [网络代理](operations/network-proxy.md)
- [故障排查](operations/troubleshooting.md)

### 辅助资料（非架构基线）
- 环境搭建手册：`docs/manual/v1.0/`（安装步骤，权威）
- 历史知识库：`docs/knowledge/`（EPR / lessons-learned，审计价值，不宣称当前架构）
- 新手指南：`docs/user/AI-Dev-OS新手使用指南.md`
- 部署说明：`docs/deployment/README.md`
- 历史归档（**NOT AN IMPLEMENTATION SOURCE**）：`docs/archive/`

## 状态枚举（文档内统一使用）

| 状态 | 含义 |
|---|---|
| VERIFIED_RUNTIME | 已在运行实例/真实 E2E 验证 |
| VERIFIED_TARGETED | 仅通过 targeted/集成测试验证 |
| IMPLEMENTED_NOT_RUNTIME_VERIFIED | 已实现，未做真实运行时验收 |
| BLOCKED | 被依赖/决策阻塞 |
| NOT_IMPLEMENTED | 未实现 |

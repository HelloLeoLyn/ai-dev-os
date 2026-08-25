# AI Dev OS

当前版本：v1.2.2（架构基线：Phase 1A canonical pipeline，2026-08-25）

## 文档

**权威文档源：📖 [`docs/README.md`](docs/README.md)**（架构 / 业务流程 / 开发红线 / 运维）

- 架构：`docs/architecture/`（唯一主链、Authority 模型、Provider 路由、ADR）
- 流程：`docs/workflows/`（生命周期、READ_ONLY、READ_WRITE、Review/Delivery、失败恢复、Timeline 规则）
- 开发：`docs/development/`（实施红线、Work Package 模板、验证策略）
- 运维：`docs/operations/`（本地启动、运行时验证、网络代理、故障排查）
- 历史归档（**NOT AN IMPLEMENTATION SOURCE**）：`docs/archive/`

## Quick Start / 新手从这里开始

> 第一次接触 AI Dev OS？从这里开始。完整版见 📖 [AI Dev OS 新手使用指南](docs/user/AI-Dev-OS新手使用指南.md)。

### AI Dev OS 是什么

AI Dev OS 是一个 AI 开发操作系统：你把任务用自然语言写下来，它负责规划、执行、验证并汇报结果。你只需要学会三件事：**创建任务 → 审批 → 看结果**。

### 适合做什么

- 让 AI 分析代码、审计问题、诊断故障、输出报告（READ_ONLY 任务）
- 让 AI 修改代码、修复 Bug、重构、补测试（READ_WRITE 任务）
- 把重复的"读代码、写代码、跑测试"交给 AI，你做审批和把关

### 第一次使用前需要什么

- 一台开发机（Java 21 + Node.js + Docker，搭建步骤见 `docs/manual/v1.0/`）
- 一个模型提供方凭据（如 DeepSeek API Key），放在仓库外 `~/.config/ai-dev-os/secrets.env`（模板：`services/orchestrator/scripts/secrets.env.example`）
- 一个现代浏览器

### 如何启动

一键启动前后端（推荐）：

```bash
cd services/orchestrator/scripts
./start-all.sh
```

分开启动：

```bash
# 终端 1：后端
./start-backend.sh

# 终端 2：前端
./start-frontend.sh
```

使用 PostgreSQL 持久化（需先在 secrets.env 配置 `AI_DEV_OS_POSTGRES_PASSWORD`）：

```bash
./start-backend-postgres.sh
```

### 浏览器访问地址

- 前端：http://localhost:3000
- 后端 API 文档：http://localhost:8080/doc.html

### 执行模型说明

- 唯一执行主链与状态 Authority 见 `docs/architecture/canonical-execution-pipeline.md` 与 `docs/architecture/state-and-authority-model.md`。
- 当前未闭环项（真实 Provider 401、PostgreSQL human_approvals 表、Delivery 运行时验收、Timeline 状态缺口）如实记录在 `docs/architecture/state-and-authority-model.md`，不宣称已完成。

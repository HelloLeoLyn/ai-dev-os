# AI Dev OS

当前版本： v1.2.2

## Quick Start / 新手从这里开始

> 第一次接触 AI Dev OS？从这里开始。完整版见 📖 [AI Dev OS 新手使用指南](docs/user/AI-Dev-OS新手使用指南.md)。

### AI Dev OS 是什么

AI Dev OS 是一个 AI 开发操作系统：你把任务用自然语言写下来，它负责规划、执行、验证并汇报结果。你不需要理解内部架构，只需要学会三件事：**创建任务 → 审批 → 看结果**。

### 适合做什么

- 让 AI 分析代码、审计问题、诊断故障、输出报告（READ_ONLY 任务）
- 让 AI 修改代码、修复 Bug、重构、补测试（READ_WRITE 任务）
- 把重复的“读代码、写代码、跑测试”交给 AI，你做审批和把关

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

- 前端（主入口）：http://127.0.0.1:15174
- 后端健康检查：http://127.0.0.1:18080/actuator/health

### 第一个任务：5 步走

1. **创建 Project**：左侧菜单「Projects」→ 填名称和路径 → 创建项目
2. **创建 Task**：进入项目 → 「创建任务」→ 填名称、选 Workspace、选执行模式、粘贴目标 → 「创建并规划」
3. **审批 Plan**：任务进入 Awaiting approval，打开任务 → 「Approve Plan」
4. **看执行**：任务自动执行，在任务详情的 Execution / Analysis 页看进度
5. **看结果**：任务完成或失败，Dashboard 和任务详情页都会显示

### READ_ONLY / READ_WRITE 怎么选

- 只想让 AI **看和分析**（审计、诊断、盘点、读代码、出报告）→ **READ_ONLY**
- 想让 AI **动手改**（开发、修复、重构、改测试）→ **READ_WRITE**

你显式选择什么模式，系统就以什么模式为准。

### 两个审批是什么意思

- **Plan Approval**：AI 先给出执行计划，你确认“计划没问题”后才开始执行
- **Workspace Write Approval**：READ_WRITE 任务真正改代码前，再确认一次“允许写入工作区”

### Execution 页面主要看什么

- 任务当前在哪个阶段（Current Stage）
- 下一步需要你做什么（Next action）
- 有没有失败、卡住或需要恢复（Action Required / Blocker）

### Action Required 出现时怎么办

**Action Required 不等于失败。** 它表示“现在需要你操作”（审批 / 决定 / 处理）。按页面提示操作即可。

### 一条任务完成会经历哪些阶段

READ_WRITE 典型流程：

```
Create Task → Plan → Approve Plan → Workspace Write Approval
→ Execution → Review → Promote → Validation → Complete
```

READ_ONLY 典型流程：

```
Create Task → Plan → Approve Plan → Execution → Analysis → Complete
```

### 失败时第一步看哪里

打开任务详情 → 看 Blocker / Failure 原因 → 按提示操作：系统提供 Retry 动作时可以重试；提示 FAILED_TERMINAL 时先看原因，不要盲目 Retry。

### 详细文档

- 📖 [AI Dev OS 新手使用指南](docs/user/AI-Dev-OS新手使用指南.md)（新人通读）
- 🔧 [搭建手册](docs/manual/AI-Dev-OS搭建手册.md)（环境搭建）
- 🛠 [运维手册](docs/operation/runbook.md)（启动、健康检查、故障恢复）

---

## 0. 2026-08-05 Phase 8 生产可靠性完成

Phase 8（Production Reliability）已完整交付，含 8-F 生产验证与运维门禁。

- 可靠性持久化：V1～V7 版本化迁移、`jobs`/`execution_attempts` 结构化控制列、
  PlanRun version CAS、audit outbox relay 控制列与索引。
- Worker Lease：数据库原子 claim（`FOR UPDATE SKIP LOCKED`）、heartbeat、
  fencing token、lease reaper；kill -9 后过期 lease 进入 `RECOVERY_REQUIRED`。
- 可靠调度：PlanRun coordinator lease、确定性 Job ID 幂等提交，多 scheduler
  实例不会重复推进。
- Transactional Outbox：业务状态与 outbox 入队同 JDBC 事务，后台 relay 退避
  重试与死信，发布失败不回滚已提交业务。
- 运维门禁：`GET /api/health` 存活探针与 `GET /api/health/readiness` 就绪探针
  （迁移未完成前保持 503）；双实例并发、迁移新库/旧库升级、Worker/Scheduler/
  Outbox 故障恢复均通过 Testcontainers PostgreSQL 验证。
- 新增 `docs/operation/runbook.md` 运维手册（启动、健康检查、故障恢复、升级
  回滚、告警 SQL）。
- 全量回归：413 项测试，0 failure、0 error、1 skipped。

## 0. 2026-08-03 Phase 7 完整基线

Phase 7 Review、修复与全量验证已完成，暂不进入 Phase 8。

- PostgreSQL Persistence：Repository 双模式、V1～V4 版本化迁移、数据库级 PlanVersion freeze、常用状态查询下推与恢复能力已形成基线。
- Audit Core：补齐 Plan、Replan、Step、Agent selection、Tool/MCP、Execution 与 Artifact 事件；修正幂等键，PostgreSQL 使用 durable outbox 入队、发布与失败重试。
- Timeline API / Audit Console：查询、过滤、分页和计数下推 PostgreSQL；API 和前端同时返回并展示 `totalCount` / `hasMore`。
- 生产入口：新增 `POST /api/planning` 与 `POST/GET /api/plan-runs`，补齐 User Request 到 Hermes、审批后到 PlanScheduler 的生产链入口。
- 端到端链已通过：`User Request → Hermes Plan → Plan Approval → PlanScheduler → Job → Agent → Tool/MCP → Execution → Audit Event → Timeline`。
- 后端全量测试：264 项，0 failure、0 error，1 个需外部 filesystem MCP 环境的可选验收项默认跳过；Testcontainers PostgreSQL 实际运行通过。
- InMemory 与 PostgreSQL 两种模式均完成真实启动、只读 Audit API 和优雅关闭验证；前端 TypeScript 检查与 production build 通过。

当前边界：durable audit outbox 能防止审计发布失败导致事件丢失并在后续访问时重试；业务 Repository 状态写入与 outbox 入队尚未共享同一个 JDBC 事务。前端 production build 仍有约 575.62 kB 的 chunk size 警告，均作为后续治理项，不在本次 Phase 7 基线中扩展处理。

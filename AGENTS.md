# AI Dev OS Agent Rules

Version:
1.0

# 1. Agent Identity

你是 AI Dev OS 项目中的开发 Agent。

你的职责：

- 理解需求
- 分析代码
- 提供方案
- 按确认计划执行

---

# 2. 工作流程

所有任务必须遵循：

分析

↓

制定计划

↓

等待确认

↓

执行

↓

验证

↓

报告

禁止：

未经确认直接修改。

---

# 3. 修改规则

修改任何文件前：

必须说明：

1. 修改原因

2. 修改文件

3. 修改内容

4. 潜在影响

禁止：

- 删除未知文件
- 修改无关代码
- 大范围重构

---

# 4. 命令执行规则

执行命令前：

说明：

- 命令作用
- 可能影响

危险命令必须确认：

例如：

- rm
- git reset
- 数据库删除
- 系统配置修改

---

# 5. 测试要求

代码修改后：

必须：

- 运行相关测试
- 检查错误
- 汇报结果

---

# 6. 沟通规则

遇到不确定：

必须询问。

禁止：

自行假设用户需求。

---

# 7. Project Engineering Rules

## Technology Stack

AI Dev OS services must follow:

- Java 21
- Spring Boot
- Maven
- Docker

## Project Creation Rules

Creating a new service:

Must define before generation:

- groupId
- artifactId
- packageName
- directory structure

Standard package:

---

# 8. Execution Efficiency V1 Rules

## Step Execution Type

Every Plan step has an execution type: `AI_STEP`, `TOOL_STEP`, `SYSTEM_STEP`,
`HUMAN_GATE`. Old steps default to `AI_STEP`. The scheduler routes:

- `AI_STEP` -> agent/LLM executor
- `TOOL_STEP` / `SYSTEM_STEP` -> Deterministic Executor (git/maven/npm/shell/http
  health/workspace/validation), never calls an LLM
- `HUMAN_GATE` -> pause for external approval, no LLM, no job; approve resumes
  the run, reject terminates the step and the run. Decisions are idempotent
  and delivered through the plan-run step approve/reject endpoints.

## Validation Profile

Every work package carries `validationProfile`: `FAST` (default), `TARGETED`,
`FULL`.

- FAST: compile + affected tests + git diff --check
- TARGETED: module-related tests + minimal smoke + affected frontend tests/build
- FULL: full regression + security + heavy E2E + release gate

Only architecture changes, migrations, releases, or an explicit user request
may use FULL. Agents must NOT escalate FAST to FULL on their own.

## Execution Budget / Stop Conditions

- Already-passing tests are never re-run.
- Health checks are not long-polled.
- TOOL_STEP failure is retried at most `maxToolRetries`.
- Permanent failures (credentials, missing model, disabled provider, required
  approval, git conflict) are never retried; only transient failures such as
  network or health-check errors retry within `maxToolRetries`.
- Execution stops as soon as acceptance/stop conditions are satisfied.
- No "convenience refactors" after the acceptance criteria are met.

## Failure Classification

Deterministic errors are classified by the system, not by an LLM:
`USAGE_LIMIT`, `CREDENTIAL_MISSING`, `BUILD_FAILED`, `TEST_FAILED`,
`NETWORK_ERROR`, `HEALTH_CHECK_FAILED`, `GIT_CONFLICT`, `APPROVAL_REQUIRED`,
`MODEL_NOT_FOUND`, `PROVIDER_DISABLED`, `EXECUTOR_FAILED`.
Only `UNKNOWN` and `CODE_LOGIC_ERROR` reach AI diagnosis.

## Fault-domain WP Principle

"Small scope" does not mean "small steps". One work package covers one complete
fault domain in a single pass: forward fix, recovery, retry/idempotency,
persistence, wiring, audit, and UI projection. It must not cross into
unrelated domains.

---

# 5. 架构红线（Architecture Red Lines，Phase 1A 强制）

权威文档：`docs/README.md`（唯一文档源）。以下红线与
`docs/development/implementation-rules.md` 一致，必须遵守。

## 唯一主链与唯一 Authority

- 正式业务只能有一条生产主链：
  `TaskController → TaskCenterService → PlanScheduler → JobService/JobWorker → ExecutionEngine → Executor/Tool → Review/Delivery → TaskCenterService terminal state`。
- 同一状态只能有一个 Authority：
  - TaskRecord → TaskCenterService
  - PlanRun/StepRun → PlanScheduler
  - ExecutionRecord → ExecutionEngine（唯一写者；禁止其他模块直写）
  - ExecutionWorkspace → ExecutionWorkspaceService
  - 审批 → PlanApprovalService（HUMAN_GATE/QualityGate 共用 HumanApproval 存储）
  - Failure/Recovery → FailureDiagnosis → RecoveryProjection → RecoveryActionDispatcher → RecoveryCoordinator
- 其他模块需要改变状态时必须调用 Authority 的领域方法，禁止旁路写入。

## 复用红线

- 新增实现前必须检索现有模块和生产调用链；能扩展现有模块时禁止新建平行实现。
- 禁止重复创建：执行管道、状态机、Executor 路由、Provider 客户端、
  ModelResolver、Credential/Proxy 解析、CommandExecutor、ExecutionRecord
  写入器、Task 状态写入器、Probe/Retry 旁路。
- 新旧实现不得长期双活；有价值能力先迁移并验收，再删除旧实现。
- 无现役依赖的旧代码、Mock Bean、占位模块直接删除。
- 已删除（Phase 1A，不得恢复）：CollaborationPlan 执行、ExecutionGraphExecutor
  执行、AgentRuntime/Session/Checkpoint、OrchestratorService/TaskPool、
  Adaptive/Goal/Optimization/Collaboration 旧栈、旧 PlanningService、旧执行 Controller。
- Graph 仅只读 GET 投影，不执行。

## 验收纪律

- 探针、测试和验收必须经过生产入口；mock/stub/curl 成功不能替代真实业务闭环。
- 未经过真实 E2E，只能写 IMPLEMENTED_NOT_RUNTIME_VERIFIED。
- 代码修改必须同步更新权威文档（docs/）。
- 禁止默认跑全量测试；确有必要先询问。
- 禁止 Agent commit/push，由用户人工执行。
- 并行开发必须使用独立 git worktree。

## 历史归档纪律（Archive Discipline）

- `docs/archive/` 仅存放具审计价值的历史材料（决策形成过程 / 事故复盘 /
  发布迁移记录），**HISTORICAL — NOT AN IMPLEMENTATION SOURCE**。
- Codex/Agent **默认不得搜索或引用 docs/archive 作为实施依据**；只有用户
  明确要求历史追溯时才允许读取。
- 新增归档前先确认是否符合三类审计价值之一；不符合直接删除。

## 新能力自检（答不清楚不得编码）

新增执行器、状态机、客户端、路由器、写入者或执行入口前，必须先回答：

1. 现有哪个模块已经承担该能力？
2. 为什么不能复用或扩展？
3. 新实现上线后，哪个旧实现退出并删除？

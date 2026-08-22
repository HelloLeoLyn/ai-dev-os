# AI Dev OS 新手使用指南

> 写给第一次接触 AI Dev OS 的人。不需要理解内部架构，跟着顺序做就能用起来。
>
> 阅读时间：约 20~30 分钟。赶时间的话先看第 1、2、3、26 节，能跑通第一个任务。

---

## 1. 第一次打开 AI Dev OS

### 1.1 启动

在仓库根目录（`ai-dev-os`）下执行：

```bash
cd services/orchestrator/scripts
./start-all.sh
```

`start-all.sh` 会同时启动后端和前端：

- 后端：http://127.0.0.1:18080
- 前端：http://127.0.0.1:15174

也可以分开启动（两个终端）：

```bash
# 终端 1：后端
cd services/orchestrator/scripts
./start-backend.sh

# 终端 2：前端
cd services/orchestrator/scripts
./start-frontend.sh
```

> 需要 PostgreSQL 持久化时用 `./start-backend-postgres.sh`（会先检查 `AI_DEV_OS_POSTGRES_PASSWORD`，见第 1.3 节）。

### 1.2 打开页面

浏览器访问 **http://127.0.0.1:15174**。

你首先看到的是 **Dashboard（仪表盘）**，它告诉你 AI Dev OS 现在正在做什么：

| 区域 | 含义 |
| --- | --- |
| Running Tasks | 正在执行的任务数 |
| Pending Approvals | 等你审批的数量 |
| Failed Tasks / Successful Tasks | 失败 / 成功的任务数 |
| Active Projects | 当前活跃项目数 |
| Pending Approval（Human Decision） | 需要你处理的任务，点 "Review Plan →" 直接进入审批 |

左侧是主导航，按功能分组：

- **Workspace**：Dashboard / Projects / Tasks / Backlog / Workspaces
- **Execution**：Executions / Jobs / Timeline / Audit
- **AI**：Agents / Models / Memory / Skills / MCP Plugins
- **Operations**：Schedules / Validation / Network Proxy

新手主要用：**Projects**（建项目）→ **Tasks**（建任务、看任务）→ **Dashboard**（看全局）。

### 1.3 第一次使用前需要什么

- 一台开发机（Java 21 + Node.js，Docker 用于 PostgreSQL），搭建见 `docs/manual/v1.0/`
- 一个模型提供方凭据（如 DeepSeek API Key）
- 凭据放在**仓库外**的文件里：`~/.config/ai-dev-os/secrets.env`

第一次准备凭据：

```bash
cd services/orchestrator/scripts
cp secrets.env.example ~/.config/ai-dev-os/secrets.env
chmod 600 ~/.config/ai-dev-os/secrets.env
# 编辑 ~/.config/ai-dev-os/secrets.env，填入真实 key
```

格式就是 `KEY=value`，例如：

```bash
DEEPSEEK_API_KEY='sk-你的真实key'
```

启动脚本会自动从该文件加载，**不需要 export**。缺 key 时后端启动会明确报错提示（不会显示 key 本身）。

---

## 2. 创建 Project

Project（项目）是任务的隔离边界：每个项目的 Task、Memory、Agent 执行互不干扰。

1. 左侧菜单点 **Projects**
2. 在「创建项目」区域填写：
   - **项目名称**（必填），例如 `my-project`
   - **路径**（必填），例如 `/home/you/workspace/my-project`
   - 描述（可选）
3. 点 **「创建项目」**
4. 项目出现在下方「项目列表」，状态为 `ACTIVE`

创建后点项目行的 **「详情」** 进入项目页。项目页包含：

- **项目信息**：Project ID / 路径 / 仓库地址 / 默认分支 / 状态
- **Workspaces**：这个项目的执行工作区
- **Tasks**：这个项目的任务列表 + 「创建任务」按钮
- **Agent Metrics**：各 Agent 的任务统计
- **Memory**：项目记忆

> 项目路径最好指向一个真实存在的目录（可以是 git 仓库）。AI Dev OS 会在这个目录下干活。

---

## 3. 创建 Task

1. 进入项目详情页
2. 点 **「创建任务」**，弹出「创建项目任务」对话框：

| 字段 | 说明 |
| --- | --- |
| 任务名称 | 必填，建议见名知意，例如 `修复登录超时` |
| Workspace | 必填，选择该项目下的工作区（通常是 `项目路径 (main)`） |
| 执行模式 | 必填，**READ_ONLY（只读）** 或 **READ_WRITE（可写）**，见第 4 节 |
| 描述 | 可选 |
| 目标（Goal） | 必填，用自然语言写清楚要让 AI 做什么 |

3. 点 **「创建并规划」**

创建后任务状态为 `PLANNING`（规划中），AI 会先生成一份执行计划（Plan），**不会直接动手改东西**。

> 如果对话框里执行模式默认是 READ_ONLY，而你的任务需要改代码，记得手动切到 READ_WRITE。

---

## 4. READ_ONLY 与 READ_WRITE

这是最重要的两个概念。创建任务时二选一，决定 AI 能不能改代码。

### READ_ONLY（只读）

**适合**：

- 分析
- 审计
- 诊断
- 盘点
- 阅读代码
- 输出报告

**正常情况下**：

- 不修改代码
- 不需要 Workspace Write Approval
- 不要求 ChangeSet
- 不进入 Commit / Push / PR

### READ_WRITE（可写）

**适合**：

- 开发
- 修复
- 重构
- 修改配置
- 修改测试

**正常情况下**：

```
Plan → Workspace Write Approval → Execution → Review
→ Promote → Change → Validation → Delivery
```

**重要规则**：如果你在创建任务时**显式选择了 executionMode，系统必须以你的选择为准**——不会因为你 Goal 里写了“检查/审计”字样就把 READ_WRITE 压成 READ_ONLY，也不会因为写了“修复”就把 READ_ONLY 升成 READ_WRITE。

### 4.1 READ_ONLY 示例

**任务目标**：

```text
分析 services/orchestrator 中所有可能无限阻塞的 ProcessBuilder / waitFor 使用点，并输出报告。
```

**模式**：READ_ONLY

**用户创建后会看到什么**：

- 任务创建后进入 `PLANNING`，Current Stage = `Awaiting approval`
- Plan 批准后进入 Execution，AI 读代码、分析、写报告
- 完成后任务显示报告结果，状态变为 `COMPLETED`

**哪些阶段正常**：

```
Create Task → Plan → Approve Plan → Execution → Analysis → Complete
```

**为什么不应该出现 Workspace Write Approval**：

READ_ONLY 不写代码，自然不需要“允许写入工作区”的确认，也不产生 ChangeSet、不进入 Commit / Push / PR。如果你在 READ_ONLY 任务里看到 Workspace Write Approval 或 Commit / Push 阶段，那是不正常的（可能执行模式被设成了 READ_WRITE），先停下来检查。

### 4.2 READ_WRITE 示例

**任务目标**：

```text
修复 READ_ONLY Task 执行完成语义，并补充最小测试。
```

**模式**：READ_WRITE

**完整流程**：

```
Create Task → Plan → Approve Plan → Workspace Write Approval
→ Coding → Review → Promote → Validation → Complete
```

**每个需要人工介入的节点**：

| 节点 | 你该做什么 |
| --- | --- |
| **Approve Plan** | 检查 AI 的执行计划（改哪些文件、怎么做）→ 批准或拒绝（第 7 节） |
| **Workspace Write Approval** | Coding 前确认允许 AI 写入工作区 → 确认改动范围后批准（第 9 节） |
| **Review** | Coding 完成后审查改动 → 满意批准，不满意拒绝（第 12 节） |
| **Promote** | 确认把工作区成果提升为正式变更（第 13 节） |
| **Validation / Quality Gate** | 验证结果不达标时拍板：通过或退回修复（第 15、16 节） |

其余阶段（Coding、Change、Commit 等）按计划自动进行，不需要你盯着。

---

## 5. Task 生命周期

一条任务从创建到结束，主要经历：

```
Create Task
→ Planning（生成计划）
→ Plan Approval（你审批计划）
→ Execution（AI 执行）
→ [READ_WRITE 才有：Workspace Write Approval → Coding]
→ Analysis / Review
→ [后续阶段按任务类型：Promotion / Change / Validation / Commit / Push / PR / CI]
→ Complete
```

任务状态（Status）你在列表里会看到：

- `PLANNING`：正在生成计划 / 等你审批计划
- `RUNNING`：已批准，正在执行
- `COMPLETED`：成功完成
- `FAILED_TERMINAL`：失败且无法恢复
- 其他状态见第 22 节

**你现在看到什么**：任务列表（Tasks 页）每一行显示 Task 名称、Current Stage、Approval、Status、Project、Mode、Created、Updated。

---

## 6. Planning

创建任务后进入 Planning：

- 状态：`PLANNING`
- Current Stage：`Awaiting approval`
- Next Action：`Review Plan approval`

AI 会把你的 Goal 拆成几步，例如：

```
Modify code → Human approval → Record run bookkeeping
```

每一步会标注：

- **Agent**：谁来执行（如 coder）
- **Capabilities**：能力（如 coding, git）
- **Failure Policy**：失败策略（如 STOP_PLAN）
- **Expected Artifact**：预期产物（如 changes.patch）

**你下一步该做什么**：打开任务 → 看 Plan → 审批（见第 7 节）。计划不满意就 Reject，并填原因。

---

## 7. Plan Approval

Plan Approval 是**第一次人工把关**：确认 AI 的执行计划没问题。

位置：任务详情页底部（或 Dashboard 的 Pending Approval 点 "Review Plan →"）。

审批区有：

- **Approver**：审批人（默认 `USER`，一般不用改）
- **Reject reason**：拒绝原因（Reject 时必填）
- **「Reject」**：拒绝计划，AI 会重新规划或停下
- **「Approve Plan」**：批准计划，任务开始执行

点 Approve Plan 后弹出确认框，显示：

- Task（任务名）
- Workspace
- **Execution Mode**（注意核对：READ_ONLY 还是 READ_WRITE）
- Agent
- Steps（步骤数）

确认无误后点 **「Confirm Approval」**，任务进入 `RUNNING`。

> **经验**：批准前重点看两件事——执行模式对不对、步骤里有没有意外操作（比如 READ_ONLY 任务不该有"修改代码"步骤）。

---

## 8. Workspace / Sandbox

Workspace 是任务实际干活的目录。

- 每个 Project 可以有多个 Workspace（项目详情页 → 「创建 / 接入 Workspace」）
- 创建任务时选择一个 Workspace
- 任务详情页会显示当前任务的 Workspace ID

**你只需要知道**：任务在哪个目录下执行、改的是哪个目录的文件，都在任务详情页写着。

---

## 9. Workspace Write Approval

Workspace Write Approval 是**第二次人工把关**，只出现在 **READ_WRITE** 任务：AI 准备真正往工作区写代码之前，再问你一次"允许我写入吗"。

- **什么时候出现**：READ_WRITE 任务 Plan 批准后、正式 Coding 前
- **为什么存在**：防止 AI 未经确认就改动你的代码
- **READ_ONLY 任务不会出现它**

出现时：看它要写什么（通常是按已批准的 Plan 写代码），没问题就批准。

---

## 10. Execution

Plan 批准后任务进入 Execution（执行）：

- 任务详情页顶部：Current Stage / Next Action
- 左侧标签可以切换：**Overview / Plan / Execution / Analysis / Timeline**

Execution 阶段看什么：

- 当前执行到第几步
- 每步的输出 / 日志
- 有没有卡住（长时间不动 = 可能 SUSPECTED_STALL，见第 22 节）

**你下一步该做什么**：大部分时候不用管，等它跑。出现 Action Required 或失败时再介入（见第 22、23 节）。

---

## 11. Workflow / Current Stage / Progress State

任务详情页顶部固定显示两行：

- **Current stage**：现在处于哪个阶段（如 `Awaiting approval`、`Executing`、`Awaiting review`、`Completed`）
- **Next action**：下一步需要做什么（如 `Review Plan approval`、`Approve workspace write`、`No action required`）

Progress State 表示进度状态：

- `RUNNING`：正常推进中
- `WAITING_HUMAN`：在等你操作（审批 / 决定）
- `WAITING_EXTERNAL`：在等外部系统（如远端仓库）
- `SUSPECTED_STALL`：可能卡住了
- `FAILED_RECOVERABLE`：失败了但可恢复
- `FAILED_TERMINAL`：失败且终止

**原则**：看到 `WAITING_HUMAN` 就是"该你动手了"；其他状态先看 Details 再说。

---

## 12. Review

Review 是执行完成后的**结果审查**阶段（主要在 READ_WRITE 流程中）。

- AI 完成编码后，把改动结果交给你审
- 看改了什么、是否符合 Plan
- 满意 → 批准进入下一阶段；不满意 → 拒绝并要求修改

**你下一步该做什么**：打开任务，看改动内容，做出批准 / 拒绝决定。

---

## 13. Promotion

Promotion 是把执行工作区里的成果**提升为正式变更**（Change）的动作。

简单理解：

- 执行时改的是工作区副本
- Promote = 确认"这份改动可以成为正式变更"

一般在 Review 通过后进行。需要你确认时页面会有明确提示。

---

## 14. Change

Change（变更）是"正式要落地的改动集合"，比工作区草稿更正式。

- Change 记录：改了什么文件、为什么改
- 后续的 Validation / Commit / Push 都基于 Change 进行
- READ_ONLY 任务**不产生** Change（这是正常现象）

**你现在看到什么**：任务 Timeline 或 Change 相关页面会出现 Change 记录。

---

## 15. Validation

Validation 是**验证阶段**：确认改动没有破坏东西。

- 运行针对性的测试 / 检查
- 只跑和本次改动相关的验证（默认不做全量回归，除非任务明确要求）

验证通过 → 继续往下；验证失败 → 回到修复，或进入失败处理（第 22 节）。

---

## 16. Quality Gate

Quality Gate 是验证阶段的质量关卡：验证结果不达标时，任务会停在关卡前等你决定。

- 通过（approve）→ 继续
- 拒绝（reject）→ 返回修复

**Action Required 出现在这里时**：说明质量关卡需要你拍板。先看验证结果详情再决定，不要盲目通过。

---

## 17. Commit

Commit 是把正式变更提交到本地 git：

- 发生在 Change 通过验证之后
- 提交信息由系统按变更内容生成

**注意**：AI Dev OS 的 Commit 是任务流程的一部分（写进任务的 git 仓库）。如果你不希望它提交，可以在任务目标里明确写"不要 commit"。

---

## 18. Remote Push

Remote Push 是把本地提交推送到远程仓库（如 GitHub）。

- 可能出现在 Commit 之后
- 部分场景需要 **Remote Push Approval**（人工确认推送）
- 推送失败时任务会记录失败证据，可恢复后重试

**什么时候会触发**：任务目标要求交付到远程时。不想推远程就在 Goal 里说明。

---

## 19. Pull Request

Pull Request 阶段：改动以 PR 形式提交给代码评审（如果仓库流程需要）。

- 系统创建 PR / 或给你 PR 链接
- PR 的合并通常在 AI Dev OS 之外完成（由你或团队在 GitHub 操作）

---

## 20. CI

CI 阶段：远程持续集成（如 GitHub Actions）跑你的改动。

- 任务会等待 CI 结果
- CI 失败 → 任务进入失败处理

**你现在看到什么**：任务状态为 `WAITING_EXTERNAL`（等外部 CI），或 CI 结果出现在任务详情里。

---

## 21. Complete

任务完成：

- 状态变为 `COMPLETED`
- Dashboard 的 Successful Tasks +1
- 任务详情页展示最终结果 / 报告

**收尾检查**：

1. 结果是不是你要的
2. 有没有遗留的未批准节点
3. 需要的话把关键结论记到项目 Memory

---

## 22. Action Required 指南（看到 Action Required 时怎么办）

**先记住一句话：Action Required 不等于失败。**

它只是告诉你“现在需要你操作”。页面上的 Current Stage / Next action 会写清楚要你做什么。按下面的对照处理：

| 出现位置 | 你看到什么 | 你该做什么 |
| --- | --- | --- |
| **Plan Approval** | 任务停在 Awaiting approval，Next action = Review Plan approval | 打开任务看计划 → Approve Plan 或 Reject（第 7 节） |
| **Workspace Write Approval** | READ_WRITE 任务 Coding 前提示允许写入工作区 | 确认改动范围符合已批准的 Plan → 批准（第 9 节） |
| **Review** | 执行完成后的结果审查 | 看改动内容 → 批准或拒绝（第 12 节） |
| **Promote** | 确认把工作区成果提升为正式变更 | 确认无误 → 允许 Promote（第 13 节） |
| **Quality Gate** | 验证结果未达标，停在质量关卡前 | 看验证详情 → 通过或拒绝（第 16 节） |
| **Remote Push Approval** | 确认把本地提交推送到远程仓库 | 确认目标仓库正确 → 批准（第 18 节） |

**处理原则**：

1. 先看 Next action 写了什么，按提示操作
2. 批准前核对关键信息（执行模式、改动范围、目标仓库）
3. 不确定就点开详情看证据，不要盲目点批准
4. 处理完后任务会自动继续，不需要额外操作

---

## 23. Failure / Blocker / Recovery

任务失败或卡住时，先看任务详情里的 **Blocker / Failure 原因**，再决定怎么办。

五种状态，新人只需要记这四个判断：

| 状态 | 含义 | 你该做什么 |
| --- | --- | --- |
| `WAITING_HUMAN` | 在等你操作 | **动手操作**（审批 / 决定 / 提供信息） |
| `WAITING_EXTERNAL` | 在等外部系统（如 CI、远端仓库） | 等，或检查外部系统是否正常 |
| `SUSPECTED_STALL` | 可能卡住了（一段时间没进展） | 先点 **Refresh / 看 Details** 确认，再决定是否处理 |
| `FAILED_RECOVERABLE` | 失败了，但系统提供明确恢复/重试动作 | **只在有明确 Retry 动作时**重试 |
| `FAILED_TERMINAL` | 失败且终止，重试无意义 | **看 Blocker / Evidence，不要盲目 Retry**；必要时新建任务处理根因 |

**失败时第一步看哪里**：

1. 打开任务详情
2. 找 Blocker / Failure 原因 / Evidence
3. 判断属于上表哪种
4. 再决定：操作 / 等待 / 刷新 / 重试 / 放弃

---

## 24. Retry 应该什么时候使用

- ✅ **可以重试**：系统明确提供 Retry / 恢复动作，且失败原因是临时性的（网络抖动、外部服务未就绪、验证超时）
- ⛔ **不要盲目重试**：
  - `FAILED_TERMINAL`（重试也救不回来）
  - 失败原因没有变化（同样的错重试只是浪费时间）
  - 任务目标本身有问题（先改 Goal 或新建任务）

**一句话**：有明确 Retry 按钮且原因像临时的 → 重试；否则先看证据。

---

## 25. Advanced Details 是什么

任务详情页有 **「Technical Details」** 按钮，点开是给排查问题的人看的原始信息：

- 任务状态机的底层字段
- Plan Snapshot（计划快照）
- 各步骤的原始记录 / 事件

**新手不需要主动看它**。遇到问题时，先看面向用户的 Current Stage / Next Action / Blocker；Technical Details 是"进阶排查"用的。

---

## 26. 常见问题

**Q1：任务一直停在 Awaiting approval，怎么办？**
它是在等你。打开任务 → 看 Plan → Approve 或 Reject。

**Q2：我的 READ_ONLY 任务怎么要 Workspace Write Approval？**
不正常。READ_ONLY 不应要求写入审批。检查执行模式是否被设成了 READ_WRITE（模式以创建时的显式选择为准）。

**Q3：任务失败但没看到 Retry 按钮？**
看 Blocker 原因。FAILED_TERMINAL 没有 Retry；可恢复的才有。先看证据再决定。

**Q4：Action Required 是失败吗？**
不是。它只是"需要你操作"。处理完会继续。

**Q5：前端页面打不开？**
确认后端在 18080 且健康：浏览器访问 `http://127.0.0.1:18080/actuator/health`，应返回 `{"status":"UP"}`。

**Q6：后端启动报错说缺 DEEPSEEK_API_KEY？**
按第 1.3 节准备 `~/.config/ai-dev-os/secrets.env`，再重新启动。

**Q7：创建任务时执行模式默认是 READ_ONLY？**
这是默认值。需要改代码的任务记得手动选 READ_WRITE。

**Q8：任务改了代码但没 commit？**
Commit 是任务流程的一个阶段，可能任务还没走到，或者任务目标没要求提交。需要提交就在 Goal 里写明。

---

## 27. 新手推荐操作流程

第一次用，按这个顺序走一遍：

1. **准备**：`cp secrets.env.example ~/.config/ai-dev-os/secrets.env` 并填入 key（第 1.3 节）
2. **启动**：`cd services/orchestrator/scripts && ./start-all.sh`（第 1.1 节）
3. **访问**：http://127.0.0.1:15174（第 1.2 节）
4. **建项目**：Projects → 创建项目（第 2 节）
5. **建第一个任务**：项目详情 → 创建任务，先试一个 **READ_ONLY** 的分析任务（第 3 节）
6. **审批 Plan**：Approve Plan（第 7 节）
7. **看执行**：任务详情 Execution / Analysis 页（第 10 节）
8. **等完成**：状态变 COMPLETED，看结果（第 21 节）
9. **再试 READ_WRITE**：熟悉后再创建需要改代码的任务，体验 Workspace Write Approval（第 9 节）
10. **遇到问题**：先看第 22 节判断状态，再决定操作

示例任务目标（READ_ONLY，可直接抄）：

```text
分析 services/orchestrator 中所有可能无限阻塞的 ProcessBuilder / waitFor 使用点，并输出报告。
```

示例任务目标（READ_WRITE，可直接抄）：

```text
修复 READ_ONLY Task 执行完成语义，并补充最小测试。
```

---

## 附：启动脚本说明

| 脚本 | 作用 | 端口 |
| --- | --- | --- |
| `services/orchestrator/scripts/start-all.sh` | 一键启动前后端 | 15174 / 18080 |
| `services/orchestrator/scripts/start-backend.sh` | 只启动后端（默认 local profile） | 18080 |
| `services/orchestrator/scripts/start-backend-postgres.sh` | 后端 + PostgreSQL 持久化（需 `AI_DEV_OS_POSTGRES_PASSWORD`） | 18080 |
| `services/orchestrator/scripts/start-frontend.sh` | 只启动前端 | 15174 |
| `services/orchestrator/scripts/env-secrets.sh` | secrets 加载器（启动脚本自动调用，一般不需要手动执行） | — |
| `services/orchestrator/scripts/secrets.env.example` | secrets 模板 | — |

> 所有启动脚本都会自动从仓库外 `~/.config/ai-dev-os/secrets.env` 加载凭据（见第 1.3 节）。文档中不包含任何真实 key。

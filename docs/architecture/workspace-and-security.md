# Workspace 与安全（Workspace and Security）

## 1. Workspace 模型

| 概念 | 说明 |
|---|---|
| Source workspace | 项目主工作区（git 仓库源） |
| Execution workspace | 每次任务执行隔离的 worktree（`ExecutionWorkspaceService` 创建），Authority 唯一 |
| Worktree | git worktree 隔离，任务级目录 |

`ExecutionWorkspacePromotionService` 负责 source → execution 的晋升，带
`ensureSameRepository` + `baseRevision` diff 守护（防止跨仓库/跨基线污染）。

## 2. 信任与安全边界

- `WorkspaceService.ensureReady`：READ_WRITE 任务在首个 STEP 前必须准备好
  execution workspace；失败 fail-closed（任何 step 不得被调度）。
- `DeterministicOperationExecutor`：fs.exists 等路径操作强制 workspace 边界
  （路径逃逸拒绝）；maven.test 参数白名单校验。
- 工具执行（ToolExecutionService → CommandExecutor）：shell 命令经命令执行器，
  workingDirectory 限定模块目录（ToolWorkingDirectoryResolver）。
- `patch.apply`（CodeChangeProposal）：仅消费 AI 步骤产出的结构化 proposal，
  经 ExecutionEngine TOOL_STEP 执行并记录。

## 3. 权限与审批（唯一 Authority）

- 人工门禁：HUMAN_GATE（PlanScheduler）→ `human.HumanApproval` 存储
  （canonical HUMAN_GATE/QualityGate 共用）。
- 审批入口：PlanRunController approveGate/rejectGate；PlanApprovalController；
  ToolApprovalController；QualityGateController。
- 旧 HumanController / HumanCollaborationService 已删除（Phase 1A）。

## 4. 已知缺口（如实记录）

- PostgreSQL 无 human_approvals 表（真实 HUMAN_GATE/QualityGate 写入未验证，
  P0-2）；表结构清理由后续 migration 任务处理，本任务未改数据库。

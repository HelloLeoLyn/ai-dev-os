# 系统总览（System Overview）

版本：基于 Phase 1A 最终代码（2026-08-25）。

## 1. 产品定位

AI Dev OS 是一个 AI 开发操作系统：用户以自然语言创建任务，系统负责
规划（Plan）→ 审批（Approval）→ 执行（Execution）→ 交付（Delivery）的完整闭环。

## 2. 运行模式

- **READ_ONLY**：分析/审计/诊断类任务。执行只读步骤，结束后任务直接进入
  终态（SUCCESS/FAILED），不产生代码变更。
- **READ_WRITE**：修改代码类任务。执行产生 ChangeSet → Review → Promote →
  Validation → Quality Gate → Commit → Push → PR → CI，Delivery 完成后任务
  才进入 SUCCESS（delivery-bound）。

## 3. 组件边界

| 组件 | 位置（services/orchestrator） | 职责 |
|---|---|---|
| 后端 | `src/main/java/com/aidevos/orchestrator` | Spring Boot 3.4，端口 8080 |
| 前端 | `frontend/` | Vue 3 + Vite，端口 3000（主）/ 5174（备用） |
| 数据库 | MySQL（历史 jjx_erp_db）/ PostgreSQL（ai_dev_os，生产模式） | 持久化（in-memory profile 无持久化） |
| 模型提供方 | DeepSeek API（真实链路，见 ai-provider-and-model-routing.md） | AI 生成 |

## 4. 唯一执行主链

```
TaskController
→ TaskCenterService
→ PlanScheduler
→ JobService / JobWorker
→ ExecutionEngine
→ Executor / Tool
→ Review / Delivery
→ TaskCenterService terminal state
```

详细机制见 [canonical-execution-pipeline.md](canonical-execution-pipeline.md)。

## 5. 已退役（Phase 1A，不得恢复）

- CollaborationPlan 执行管道
- ExecutionGraphExecutor 执行（Graph 仅保留只读 GET 投影）
- AgentRuntime / AgentSession / AgentCheckpoint 会话状态机
- OrchestratorService / TaskPool / TaskQueue 自主调度栈
- Adaptive / Goal / Optimization / Collaboration 旧栈
- 旧 PlanningService 生态（OrchestrationTask 版规划）
- 旧执行 Controller（/api/orchestrator、/api/runtime、/api/human、/api/goals、
  /api/optimization、/api/adaptive、/api/collaboration、/api/plans）

## 6. 保留能力

- Graph GET 只读投影（ExecutionGraphBuilder + AgentGraphController）
- HUMAN_GATE / PlanApprovalService（唯一审批 Authority）
- Review / Promote / Reject（ChangeSet）
- Repair / OpenClaw / Test 能力（canonical 承载）
- Delivery（ChangeSet → Commit → Push → PR → CI）
- Recovery（FailureDiagnosis → RecoveryProjection → RecoveryActionDispatcher → RecoveryCoordinator）

## 7. 当前未闭环项（如实记录）

见 [state-and-authority-model.md](state-and-authority-model.md) 与
[ai-provider-and-model-routing.md](ai-provider-and-model-routing.md) 的 P0/P1 清单。

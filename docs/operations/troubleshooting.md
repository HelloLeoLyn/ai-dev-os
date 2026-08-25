# 故障排查（Troubleshooting）

## 常见问题速查

| 症状 | 可能原因 | 处理 |
|---|---|---|
| AI 执行 401 | Provider 凭据被拒（P0-1） | 检查 secrets.env；按 ai-provider-and-model-routing.md 定位；不得改库绕过 |
| Task 卡 RUNNING | Delivery-bound 等待 Delivery / 真实 Provider 失败 | 查 ExecutionRecord errorCode；走 Recovery（RETRY/CANCEL） |
| PlanRun FAILED + blocker UNKNOWN | 记录薄（CLOSED-LOOP-R4 已知问题） | 改善记录完整性为后续任务；当前按恢复动作处理 |
| Timeline 显示 STATE_INCONSISTENCY（blocker） | 阶段依赖违反（workspace 先于 approval / execution 依赖 workspace） | 只允许 View Details/Refresh/Cancel；修复数据或 Cancel；禁止 Retry/Resume |
| Postgres 模式 HUMAN_GATE/QualityGate 写入未验证 | 运行实例为 in-memory profile（P0-2） | 用户提交重启后做运行时验收 |

## 一般流程

1. 先检查自身传参/调用方式（字段名、header、URL）。
2. 需要登录 → 明文密码调 /sessions/auth，**绝不改 sys_user 表**。
3. 确认服务启动方式（IDE/脚本/jar），不确定就问。
4. 任何改动数据库/配置的操作必须先问用户。

## 权威文档

- 更完整经验库：docs/troubleshooting/common-errors.md、docs/knowledge/。

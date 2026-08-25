# 运行时验证（Runtime Validation）

## 只读巡检（不创建/重试 Task）

```bash
# 健康检查
curl -s http://localhost:8080/actuator/health

# 任务与执行记录（in-memory profile）
curl -s http://localhost:8080/api/tasks

# 观测投影（canonical Authority 只读）
curl -s http://localhost:8080/api/observability/tasks/<taskId>
curl -s http://localhost:8080/api/observability/projects/<projectId>
curl -s http://localhost:8080/api/observability/agents/<agentType>
curl -s http://localhost:8080/api/observability/tools

# Graph 只读投影
curl -s http://localhost:8080/api/tasks/<taskId>/graph
```

## 验收门槛

- READ_ONLY 任务：PlanRun SUCCESS → Task SUCCESS（运行时曾验证）。
- READ_WRITE 任务：真实 Provider 401 未修复前（P0-1），真实 E2E 不可达；
  集成测试（fake provider）为 VERIFIED_TARGETED。
- Delivery 自动推进 → Task SUCCESS：未运行时验收（P0-3）。
- PostgreSQL 模式：PostgresModeApplicationStartupTest 通过；HUMAN_GATE/QualityGate
  审批记录由 repository_documents 承载（无需专用表），真实 JDBC 读写与重启持久化
  已 targeted 验证（PostgresRepositoryIntegrationTest）。

## 禁止

- 不创建/重试真实 Task（除非用户明确要求）。
- 不改数据库/配置；不重启生产实例。
- 不以 mock/stub/curl 成功宣称真实闭环验证。

# 实施红线（Implementation Rules）

本文件是架构红线，与根 `AGENTS.md` 一致。所有 Agent/Codex 实施必须遵守。

## 1. 唯一主链与唯一 Authority

1. 正式业务只能有一条生产主链（TaskController → TaskCenterService →
   PlanScheduler → JobWorker → ExecutionEngine → Executor/Tool → Review/Delivery）。
2. 同一状态只能有一个 Authority（见 state-and-authority-model.md）。
3. 其他模块需要改变状态时，必须调用 Authority 的领域方法。

## 2. 复用红线

4. 新增实现前必须检索现有模块和生产调用链。
5. 能扩展现有模块时，禁止新建平行实现。
6. 禁止重复创建：执行管道、状态机、Executor 路由、Provider 客户端、
   ModelResolver、Credential/Proxy 解析、CommandExecutor、ExecutionRecord
   写入器、Task 状态写入器、Probe/Retry 旁路。
7. 新旧实现不得长期双活。
8. 有价值能力先迁移并验收，再删除旧实现。
9. 无现役依赖的旧代码、Mock Bean、占位模块直接删除。

## 3. 验收纪律

10. 探针、测试和验收必须经过生产入口。
11. mock/stub/curl/独立客户端成功不能替代真实业务闭环。
12. 未经过真实 E2E，只能写 IMPLEMENTED_NOT_RUNTIME_VERIFIED。
13. 代码修改必须同步更新权威文档（docs/）。
14. 禁止默认跑全量测试；确有必要先询问。
15. 禁止 Agent commit/push，由用户人工执行。
16. 并行开发必须使用独立 git worktree。

## 4. 新能力自检（答不清楚不得编码）

新增执行器、状态机、客户端、路由器、写入者或执行入口前，必须先回答：

- 现有哪个模块已经承担该能力？
- 为什么不能复用或扩展？
- 新实现上线后，哪个旧实现退出并删除？

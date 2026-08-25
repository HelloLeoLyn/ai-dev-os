# ADR-003 — Reuse Before New Implementation

- 日期：2026-08-25
- 状态：ACCEPTED

## 决策

新增执行器、状态机、客户端、路由器、写入者或执行入口前，必须先回答：

1. 现有哪个模块已经承担该能力？
2. 为什么不能复用或扩展？
3. 新实现上线后，哪个旧实现退出并删除？

答不清楚不得编码。禁止重复创建：执行管道、状态机、Executor 路由、
Provider 客户端、ModelResolver、Credential/Proxy 解析、CommandExecutor、
ExecutionRecord 写入器、Task 状态写入器、Probe/Retry 旁路。

## 后果

- 新旧实现不得长期双活；有价值能力先迁移并验收，再删除旧实现。
- 无现役依赖的旧代码、Mock Bean、占位模块直接删除。

## 关联

- docs/development/implementation-rules.md

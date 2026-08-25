# ADR-004 — Production Path Verification

- 日期：2026-08-25
- 状态：ACCEPTED

## 决策

1. 探针、测试和验收必须经过生产入口；mock/stub/curl/独立客户端成功
   不能替代真实业务闭环。
2. 未经过真实 E2E，只能写 IMPLEMENTED_NOT_RUNTIME_VERIFIED。
3. 状态枚举统一：VERIFIED_RUNTIME / VERIFIED_TARGETED /
   IMPLEMENTED_NOT_RUNTIME_VERIFIED / BLOCKED / NOT_IMPLEMENTED。
4. 禁止把 targeted 测试写成 runtime E2E；禁止默认跑全量测试（确有必要先询问）。

## 后果

- 真实 Provider 401、Delivery 自动推进、Postgres HUMAN_GATE 写入等
  未验证项在权威文档中如实标记，不写成已完成。
- NetworkProbeService 固定 5 目标不含 AI provider baseUrl 被列为 P1-6 缺口。

## 关联

- docs/development/verification-policy.md
- docs/architecture/ai-provider-and-model-routing.md

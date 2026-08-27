# AI Provider 与模型路由（AI Provider and Model Routing）

## 1. 现状（Phase 1A 最终代码，如实记录）

### 模型解析双轨（未完成收口，P1-5）
| 轨 | 入口 | 模型 | 凭据 | 使用方 |
|---|---|---|---|---|
| ModelResolver（registry） | `modelregistry.ModelRegistryService` seed | deepseek-v4-flash | 有 credentialRef | canonical ExecutionEngine 路由（目标唯一轨） |
| ModelRouterService（models.yaml 直读） | `modelrouter.ModelRouterService` | deepseek-chat | 无 baseUrl/credentialRef | 遗留调用点（未并入 ModelResolver） |

**目标**：ModelRouterService 并入 ModelResolver；默认模型三处硬编码
（agents.yaml coder.model / ModelRegistryService.seedFrom /
RealAiValidationSelector.DEFAULT_MODEL）统一。状态：NOT_IMPLEMENTED。

### Provider 客户端
- `validationplan.HttpAiProviderClient`：StructuredGenerationExecutor 的真实
  HTTP 调用（POST /chat/completions）。
- 非 2xx 响应由脱敏的 `ProviderHttpException` 传递结构化证据；仅保留 HTTP
  status、归一化错误码、Provider request ID、认证 challenge 以及经脱敏和截断的
  Provider error code/type/summary。原始响应 body、API Key、`Authorization` 和
  `Proxy-Authorization` 不进入异常或日志。
- HTTP 分类保持 Provider 与代理边界：401 为 `PROVIDER_AUTHENTICATION_FAILED`；
  403 默认 `PROVIDER_ACCESS_DENIED`，仅当结构化 error code/type 明确表示 invalid 或
  revoked API key/token/credential 时归为 `PROVIDER_AUTHENTICATION_FAILED`；407 为
  `PROXY_AUTHENTICATION_FAILED`；429 为 `RATE_LIMITED`；5xx 为
  `TEMPORARY_PROVIDER_FAILURE`。未知非 2xx 保持 `PROVIDER_HTTP_ERROR`。
- V1 正式支持 DIRECT 与无用户名密码的 CUSTOM Proxy；无认证代理必须保留
  Provider Bearer，且不得产生 `Proxy-Authorization` 或 407。认证代理、407 challenge
  后保持 Provider Bearer 及 Authenticated Proxy + HTTPS CONNECT 不属于 V1 承诺。
- **真实调用 = 401**（`DEEPSEEK_API_KEY` 存在于进程环境与 secrets 文件，仍被拒）。
  状态：BLOCKED。这是 READ_WRITE 全闭环从未在运行时成功的根因之一。

### 验证规划选择
- `RealAiValidationSelector` 默认 disabled（`aidevos.validation.ai-selector` 未配置）→
  生产默认走 `DisabledAiValidationSelector`。状态：如实记录（未启用真实 LLM 验证规划）。

## 2. 探针与验收纪律

- 网络探针（NetworkProbeService）固定探测 5 个目标（OpenClaw Gateway/CDP/GitHub/
  npm/Trivy），**不含 AI provider baseUrl** → Probe 与真实 Provider 请求不同路（P1-6）。
- mock provider / stub 脚本 / curl 成功 **不能** 替代真实 Provider 业务闭环
  （ADR-004；见 development/implementation-rules.md）。

## 3. 凭据与代理

- 凭据存放：仓库外 `~/.config/ai-dev-os/secrets.env`（模板：
  `services/orchestrator/scripts/secrets.env.example`）。
- 代理：`network.ProxyEnvironmentService` + `NetworkAwareHttpClientFactory`
  （canonical 统一工厂）；CI/PR/HTTP_HEALTH 客户端仍有 4 处
  `HttpClient.newBuilder()` 绕代理工厂（P1-8，未统一）。

## 4. 状态

| 项 | 状态 |
|---|---|
| 模型单轨（ModelResolver） | NOT_IMPLEMENTED（P1-5） |
| 真实 Provider 链路（401） | BLOCKED（P0-1） |
| Probe 同路 | NOT_IMPLEMENTED（P1-6） |
| 代理统一 | NOT_IMPLEMENTED（P1-8） |
| 真实 E2E（READ_WRITE 全闭环） | IMPLEMENTED_NOT_RUNTIME_VERIFIED |

## 5. P0/P1 Backlog

| ID | 目标版本 / 优先级 | 状态 | 未来验收要求 |
|---|---|---|---|
| `AUTHENTICATED-PROXY-HTTPS-CONNECT-SUPPORT-V1` | V1.1 / P1 | DEFERRED | 通过认证代理建立真实 HTTPS CONNECT；完成 407 challenge；Provider Bearer 与代理凭据严格隔离，`Proxy-Authorization` 不进入 Provider、异常或日志 |

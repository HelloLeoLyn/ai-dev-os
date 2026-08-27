# 网络代理（Network Proxy）

## 统一入口

- `NetworkAwareHttpClientFactory`：canonical HTTP 客户端工厂（应用代理环境）。
- `ProxyEnvironmentService`：代理环境解析。

## V1 支持范围

- 正式支持 `DIRECT`。
- 正式支持不含用户名、密码且不会发起 407 challenge 的 `CUSTOM` HTTP Proxy。
- V1 不承诺认证代理、407 challenge 后保持 Provider Bearer，以及认证代理下的
  HTTPS CONNECT；这些能力不得作为 V1 发布门禁或通过手工拼接
  `Proxy-Authorization` 绕过统一工厂实现。

## 已知缺口（如实记录）

- NetworkProbeService 固定探测 5 个目标（OpenClaw Gateway / CDP / GitHub /
  npm / Trivy，HEAD / 8s），**不含 AI provider baseUrl** → Probe 与真实
  Provider 请求不同路（P1-6）。
- CI / PR / HTTP_HEALTH 客户端仍有 4 处 `HttpClient.newBuilder()` 绕代理工厂
  （P1-8，未统一）。新增 HTTP 客户端必须使用 NetworkAwareHttpClientFactory。
- `AUTHENTICATED-PROXY-HTTPS-CONNECT-SUPPORT-V1` 已作为 V1.1/P1 延期项登记在
  `docs/architecture/ai-provider-and-model-routing.md` 的唯一 P0/P1 清单。

## 代理故障排查

- 见 docs/knowledge/lessons-learned/network/network-proxy.md（历史经验）与
  docs/troubleshooting/common-errors.md。

# 网络代理（Network Proxy）

## 统一入口

- `NetworkAwareHttpClientFactory`：canonical HTTP 客户端工厂（应用代理环境）。
- `ProxyEnvironmentService`：代理环境解析。

## 已知缺口（如实记录）

- NetworkProbeService 固定探测 5 个目标（OpenClaw Gateway / CDP / GitHub /
  npm / Trivy，HEAD / 8s），**不含 AI provider baseUrl** → Probe 与真实
  Provider 请求不同路（P1-6）。
- CI / PR / HTTP_HEALTH 客户端仍有 4 处 `HttpClient.newBuilder()` 绕代理工厂
  （P1-8，未统一）。新增 HTTP 客户端必须使用 NetworkAwareHttpClientFactory。

## 代理故障排查

- 见 docs/knowledge/lessons-learned/network/network-proxy.md（历史经验）与
  docs/troubleshooting/common-errors.md。

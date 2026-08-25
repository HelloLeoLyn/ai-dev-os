# 本地启动（Local Startup）

## 前置

- Java 21 + Node.js 18+ + Docker（搭建见 docs/manual/v1.0/）
- 模型凭据：`~/.config/ai-dev-os/secrets.env`（模板
  `services/orchestrator/scripts/secrets.env.example`）
- MySQL `jjx_erp_db`（root/123456）或 PostgreSQL（ai_dev_os，生产模式）

## 一键启动

```bash
cd services/orchestrator/scripts
./start-all.sh
```

分开启动：

```bash
./start-backend.sh        # 后端 8080
./start-frontend.sh       # 前端 3000（主）
```

PostgreSQL 持久化模式（需 secrets.env 配 AI_DEV_OS_POSTGRES_PASSWORD）：

```bash
./start-backend-postgres.sh
```

## 端口与 Profile

| 服务 | 地址 | 说明 |
|---|---|---|
| 后端 | http://localhost:8080 | profile: local（in-memory）/ postgresql |
| 前端 | http://localhost:3000（主）、5174（备用） | Vite dev |
| API 文档 | http://localhost:8080/doc.html | springdoc |

## 登录（测试）

```bash
curl -s -X POST "http://localhost:8080/sessions/auth" \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"<明文密码>"}'
# 响应 data.token；后续请求头：token: <TOKEN>
```

## 状态

- 本文件与环境搭建权威手册（docs/manual/v1.0/）一致；端口/profile 与
  `services/orchestrator/scripts/*.sh` 一致（如不一致以脚本为准并更新本文件）。

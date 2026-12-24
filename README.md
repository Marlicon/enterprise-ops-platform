# Enterprise Ops Platform

政企客户服务与营销运营场景的单应用全栈示例。Spring Boot 3 + MySQL 8.4 + Redis + Vue 3，把指标查询、业务台账、工单/合同/订单和四角色权限放在一个进程里，同时给配套的 SentinelOps 提供受限只读 SQL 接口。

仓库里的业务数据、合同和账号都是合成数据，用于本地演示和评测。默认口令只能在本机使用。

配套仓库：[SentinelOps](https://github.com/Marlicon/sentinel-ops)（项目二，负责自然语言诊断、证据检索、整改草案与经验回流）。两个仓库可以独立启动。

## 架构

```text
Vue 3 控制台
      │ HTTP
      ▼
platform-app (Spring Boot 3 / JDK 17, :8080)
  ├─ 身份、RBAC、租户/数据范围、Idempotency-Key
  ├─ 指标查询：口径校验 → 缓存/成本闸门 → MySQL 物化视图
  ├─ sql-query 只读网关（OPS_ADMIN + 当前用户 token，供 SentinelOps 调用）
  ├─ 工单 / 合同 / 订单 / 满意度业务闭环
  └─ 运行异常自动检测
      │
      ├─ MySQL 8.4：business_db + gateway_db
      └─ Redis：登录态、查询快照、结果缓存、限流与并发许可
```

目录说明：

- `platform-core/`：领域模型、Mapper、SQL 解析与鉴权、查询/缓存策略、业务服务
- `platform-app/`：唯一可部署的 Spring Boot 应用，负责 HTTP 入口、双数据源和静态前端托管
- `frontend/`：Vue 3 + TypeScript + Vite 控制台
- `sql/v2/`：当前 `sentinelops_data_v2` 合成种子（`sql/v1/` 仅作历史保留，不再挂载）
- `docker/`：Compose 与 MySQL 初始化脚本
- `tools/`：业务闭环、身份/安全/RBAC、幂等、压测和 sql-query 契约检查脚本
- `monitoring/`：可选的 Prometheus / Grafana 配置

## 功能

- **受控指标查询**：指标目录与版本、维度/过滤校验、MySQL 物化视图、Redis 快照与结果缓存、单飞、`EXPLAIN` 成本/扫描行数闸门、限流与排队保护、安全错误码。
- **四角色工作台**：平台运营、客户经理、企业管理员、客服；菜单、数据范围和接口鉴权按角色区分。
- **业务闭环**：企业、产品、订单、合同、服务工单、满意度；工单创建支持 `Idempotency-Key` 幂等与并发保护。
- **合同与 SLA**：合同版本、条款原文、赔付口径，以及服务工单的超期/满意度流转。
- **Text2SQL 接口**：`POST /api/v1/agent/sql-query`，仅 `OPS_ADMIN`、仅单条 `SELECT`，带 AST 白名单、行级权限、成本闸门和审计。
- **运行异常自动检测（M8）**：定时对原始表做 `CHECKSUM TABLE` 指纹，变化后自动生成异常快照与检测记录。
- **控制台**：运营总览、指标查询、业务台账、工单、合同、指标管理、审计等页面。

## 实测结果

以下数据来自 2026-12-22 的本机压测与验收记录，环境为 Ryzen 5 9600X / 32GB，单机 Docker。公开仓库没有附原始压测 JSON，脚本保留在 `tools/`，换机器复跑数字会不同。

| 项目 | 结果 |
|---|---|
| 后端单测 | 312 例通过（platform-core 308 + platform-app 装配冒烟 4）；CI 另跑前端 typecheck 与 build |
| 查询网关（M2） | 4 个场景 200/200，吞吐 210–244 req/s，p50 38.7–46.0 ms |
| 索引与缓存（M3/M4） | 重查询加覆盖索引后 p50 降 42%–58%，11/11 场景结果一致；热查询 200/200，execute 0 |
| 过载与幂等（M5） | 过载压测无成功泄漏；同 key 并发建单只成功 1 张，幂等 6/6 |
| 数据验收 | v2 MySQL 镜像 22/22；sql-query 契约 84 请求 / 15 项 checks / 84 条审计 |
| 权限与安全 | 4 角色 × 8 接口越权矩阵、身份/作用域/幂等检查脚本均可复跑 |

CI 默认只跑全模块单测和前端构建；Compose 冒烟、安全/契约脚本和 Testcontainers 集成测试需要 Docker，且首次初始化 v2 数据较慢，放在 `tools/` 里作为本地或发布前检查（`mvn -B -Pintegration -pl platform-core test`）。

## 快速开始

需要 Docker Desktop 或 Docker Engine + Compose。

```powershell
docker compose up -d --build

# 控制台 http://localhost:8080/
# 健康检查 http://localhost:8080/actuator/health
```

首次空卷启动会灌入 v2 合成数据：144 家企业、4,173 条订单、3,021 份合同、13,209 张工单、10 个指标、260 条异常，数据截至 2026-09-30。注意首次初始化需要几分钟到十几分钟，取决于机器磁盘。

端口冲突或想换数据目录时：

```powershell
$env:MYSQL_PORT='13306'; $env:REDIS_PORT='16379'; $env:APP_PORT='18080'
$env:QUERY_GATEWAY_DOCKER_DATA='./docker-data-v4-preview'
docker compose -p enterprise-ops-v4-preview up -d --build
```

Compose 里的数据库、Redis 口令只用于本地演示，部署到共享环境前请通过环境变量替换。

## 演示账号

口令都是 `demo-only`，仅用于本地合成数据：

| 账号 | 角色 | 说明 |
|---|---|---|
| `demo_ops_admin` | `OPS_ADMIN` | 平台运营：全局查询、指标管理、审计、sql-query |
| `demo_manager` | `CUSTOMER_MANAGER` | 客户经理：名下企业、订单、合同、工单 |
| `demo_enterprise_admin` | `ENTERPRISE_ADMIN` | 企业管理员：本企业合同与工单 |
| `demo_service_agent` | `SERVICE_AGENT` | 客服专员：工单受理、流转、评价 |
| `ops_admin` / `ops_admin_2` | `OPS_ADMIN` | 基线运营账号 |

## 开发与测试

需要 JDK 17、Maven 3.9+、Node 22。单测不需要启动 MySQL 或 Redis。

```powershell
mvn -B test

cd frontend
npm ci
npm run typecheck
npm run test -- --run
npm run build

# 可选，需要 Docker
mvn -B -Pintegration -pl platform-core test
```

`tools/` 下是业务闭环、安全/RBAC、幂等、压测与 sql-query 契约脚本，例如 `business-closure-smoke.py`、`rbac-matrix-check.py`、`m6_sqlquery_check.py`。脚本里出现的 `ci-*-password-2026` 只是测试口令。

## 数据与重置

- 当前种子在 `sql/v2/`，空卷启动自动初始化；改坏数据后重建 `mysql-v4` 卷即可恢复。
- 所有数据、合同文本和工单均为合成生成，不要往仓库里放真实客户或员工数据。

## 已知边界

- 这是一个单机演示/评测项目，不是生产级高可用系统：没有多租户 SaaS、分库分表、消息队列或异地容灾。
- 默认口令、demo 账号、HTTP 端口只适合本地；对外部署需要替换口令、启用 HTTPS 和关闭演示账号。
- v1 历史种子仅保留在 `sql/v1/`，新环境不再挂载。

## 许可与安全

MIT，见 [LICENSE](LICENSE)。安全问题请按 [SECURITY.md](SECURITY.md) 私下反馈，不要发公开 Issue 贴密钥或复现细节。第三方依赖遵循各自许可证。

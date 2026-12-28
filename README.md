# Enterprise Ops Platform

面向政企客户服务与营销运营场景的全栈示例：Spring Boot 3 + MySQL 8.4 + Redis + Vue 3，用一个应用提供受控指标查询、四角色业务工作台、工单/合同/订单闭环，以及给配套 SentinelOps 使用的受限只读 SQL 接口。

配套仓库：[SentinelOps](https://github.com/Marlicon/sentinel-ops)，负责自然语言诊断、证据检索、整改草案与经验回流。两个仓库可独立运行。

## 功能

- **受控指标查询**：指标目录与版本、维度/过滤校验、MySQL 物化视图、Redis 查询快照与结果缓存、单飞、`EXPLAIN` 成本与扫描行数闸门、限流与排队保护。
- **四角色工作台**：平台运营、客户经理、企业管理员、客服，按角色区分菜单、数据范围和接口权限。
- **业务闭环**：企业、产品、订单、合同、服务工单、满意度；工单创建支持 `Idempotency-Key` 幂等与并发保护。
- **合同与 SLA**：合同版本、条款原文、赔付口径，以及服务工单的超期与满意度流转。
- **Text2SQL 接口**：`POST /api/v1/agent/sql-query`，面向 `OPS_ADMIN`，支持单条 `SELECT`、AST 白名单、行级权限、成本闸门和审计。
- **运行异常检测**：定时检查原始表指纹，变化后自动生成异常快照。
- **Vue 控制台**：运营总览、指标查询、业务台账、工单、合同、指标管理、审计。

## 架构

```mermaid
flowchart LR
  U["浏览器 · Vue 3 控制台"] -->|"HTTP /api/v1"| A

  subgraph APP["platform-app · Spring Boot 3 / JDK 17"]
    direction TB
    A["API 入口<br/>身份 · RBAC · 租户范围 · Idempotency-Key"]
    A --> Q["受控指标查询<br/>口径 · 维度 · 过滤校验"]
    A --> BIZ["业务服务<br/>企业 · 订单 · 合同 · 工单 · 满意度"]
    A --> SQL["sql-query 只读接口<br/>AST 白名单 · 行级权限 · 审计"]
    Q --> GATE["缓存与成本闸门<br/>快照 · 结果缓存 · EXPLAIN 限额"]
    CRON["运行异常检测<br/>表指纹巡检"] --> BIZ
  end

  GATE --> MYSQL[("MySQL 8.4<br/>business_db · gateway_db")]
  BIZ --> MYSQL
  SQL --> MYSQL
  Q -.-> REDIS[("Redis<br/>登录态 · 快照 · 缓存 · 限流")]
  A -.-> REDIS
  S2["SentinelOps"] -.->|"OPS_ADMIN + 用户 token"| SQL
```

查询请求进入应用后先做身份与口径校验，再由缓存/成本闸门决定是否访问 MySQL；`sql-query` 只接受 `OPS_ADMIN` 的当前用户 token，供 SentinelOps 的 Text2SQL 调用。

主要模块：

| 目录 | 内容 |
|---|---|
| `platform-core/` | 领域模型、Mapper、SQL 解析与鉴权、查询/缓存策略、业务服务 |
| `platform-app/` | Spring Boot 应用入口、双数据源、静态前端托管 |
| `frontend/` | Vue 3 + TypeScript + Vite 控制台 |
| `sql/v2/` | 当前 `sentinelops_data_v2` 种子数据 |
| `docker/` | Compose 与 MySQL 初始化脚本 |
| `tools/` | 业务闭环、权限、幂等、压测与 sql-query 契约脚本 |
| `monitoring/` | Prometheus / Grafana 配置 |

## 界面

以下截图使用合成数据：

### 运营总览
核心指标、订单走势和业务构成一屏总览。

![运营总览](docs/screenshots/overview.png)

### 指标分析
选指标、维度和时间范围，查询结果带口径校验。

![指标分析](docs/screenshots/query.png)

### 运行异常
定时检测业务数据变化，按指标和方向筛出异常。

![运行异常](docs/screenshots/anomalies.png)

### 服务工单
工单台账、优先级和状态流转。

![服务工单](docs/screenshots/tickets.png)

### 客户经理工作台
名下客户、近期订单和合同到期提醒。

![客户经理工作台](docs/screenshots/manager-workspace.png)

### 指标管理
维护指标口径、版本和启停状态。

![指标管理](docs/screenshots/metrics.png)

### 审计中心
查询请求、拦截原因与耗时留痕。

![审计中心](docs/screenshots/audits.png)

## 快速开始

需要 Docker Desktop 或 Docker Engine + Compose。

```powershell
docker compose up -d --build
```

启动后访问控制台 `http://localhost:8080/`，健康检查 `http://localhost:8080/actuator/health`。

首次启动会初始化 v2 合成数据：144 家企业、4,173 条订单、3,021 份合同、13,209 张工单、10 个指标、260 条异常，数据截至 2026-09-30。

需要换端口或数据目录时：

```powershell
$env:MYSQL_PORT='13306'; $env:REDIS_PORT='16379'; $env:APP_PORT='18080'
$env:QUERY_GATEWAY_DOCKER_DATA='./docker-data-v4-preview'
docker compose -p enterprise-ops-v4-preview up -d --build
```

### 演示账号

口令均为 `demo-only`：

| 账号 | 角色 | 说明 |
|---|---|---|
| `demo_ops_admin` | `OPS_ADMIN` | 平台运营：全局查询、指标管理、审计、sql-query |
| `demo_manager` | `CUSTOMER_MANAGER` | 客户经理：名下企业、订单、合同、工单 |
| `demo_enterprise_admin` | `ENTERPRISE_ADMIN` | 企业管理员：本企业合同与工单 |
| `demo_service_agent` | `SERVICE_AGENT` | 客服专员：工单受理、流转、评价 |
| `ops_admin` / `ops_admin_2` | `OPS_ADMIN` | 基线运营账号 |

## 开发与测试

需要 JDK 17、Maven 3.9+、Node 22。

```powershell
mvn -B test

cd frontend
npm ci
npm run typecheck
npm run test -- --run
npm run build
```

`tools/` 下提供了业务、安全/RBAC、幂等、压测和 sql-query 契约检查脚本。需要真实 MySQL/Redis 或 Testcontainers 的检查可在本地 Docker 环境执行：

```powershell
mvn -B -Pintegration -pl platform-core test
```

## 数据

当前种子位于 `sql/v2/`，空卷启动自动初始化；需要恢复初始数据时重建 `mysql-v4` 卷即可。仓库内数据与合同均为合成生成，用于演示与测试。

## 许可与安全

MIT，见 [LICENSE](LICENSE)。安全问题请按 [SECURITY.md](SECURITY.md) 反馈。

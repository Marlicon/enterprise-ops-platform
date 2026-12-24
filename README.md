# Enterprise Ops Platform · 企业运营指标与工单平台

面向政企客户服务与营销运营场景的**单应用全栈示例**：在一个 Spring Boot 进程里同时提供受控指标查询网关、
四角色业务工作台、工单/合同/订单业务链，以及给上游 Agent 服务使用的受限只读 SQL 接口。

> 与配套的 **SentinelOps** 仓库（项目二）协同：本项目一提供业务数据和接口；项目二提供自然语言诊断、
> 证据检索、整改草案与经验回流。两个仓库独立运行、独立提交。

> **合成数据声明**：仓库内 SQL 种子、合同 PDF 与运行数据均为**合成生成**，用于功能演示与评测，不代表任何真实客户、
> 合同、账号或经营数据。演示口令仅用于本地体验，禁止用于生产环境。

## 一眼看懂

**解决什么问题**：政企运营的指标、合同、订单、工单分散且口径敏感；查询必须同时满足**口径版本、租户/角色数据范围、
缓存与成本护栏、写操作幂等、审计可追溯**。本项目用一个 Spring Boot 单应用 + MySQL 双 schema + Redis 提供
受控指标查询网关和四角色业务闭环，并给上游 Agent（SentinelOps）提供受限只读 SQL 接口。

```text
Vue 3 控制台 ──HTTP──▶ platform-app (Spring Boot 3 / JDK 17, :8080)
                         ├─ 身份 / RBAC / 数据范围 / Idempotency-Key
                         ├─ 指标查询：口径校验 → 缓存/成本闸门 → MySQL 物化视图
                         ├─ sql-query 只读网关（仅 OPS_ADMIN + 当前用户 token，供 Agent 调用）
                         ├─ 工单/合同/订单/满意度业务闭环 + 运行异常自动检测
                         ├─ MySQL 8.4：business_db + gateway_db
                         └─ Redis：登录态 / 快照 / 结果缓存 / 限流与并发许可
```

**3 个最硬的结果**（2026-12-22 实测记录；原始压测 JSON 属私有过程材料，检查脚本保留在 `tools/` 可复跑）

1. **单应用 v4 收敛且测试全绿**：从多服务/网关/消息队列收敛为单应用 + MySQL + Redis；后端 **312 例**
   （platform-core 308 + platform-app 装配冒烟 4）通过，前端 typecheck + build 通过，GitHub Actions CI 覆盖。
2. **查询网关的性能与护栏同时成立**：M2 四场景 **200/200**、吞吐 **210–244 req/s**、p50 **38.7–46.0ms**；
   M3 覆盖索引重查询 p50 降 **42%–58%**、11/11 口径一致；M4 热命中 **200/200**、execute 0；M5 过载压测无成功泄漏、幂等 6/6。
3. **数据与接口验收闭环**：v2 MySQL 镜像验收 **22/22**；`sql-query` 契约 **84 请求 / 15 项 checks / 84 审计**；
   角色/越权矩阵（4 角色 × 8 接口）、身份/安全/幂等检查脚本均可复跑。

## 功能

- **运营数据链**：运营总览 → 指标分析 → 业务台账 → 指标管理 → 查询审计/诊断。
- **受控指标查询网关**：指标目录与版本、维度/过滤校验、MySQL 物化视图、Redis 快照/结果缓存、单飞/防击穿、
  `EXPLAIN` 成本与扫描行数闸门、限流与过载排队保护、降级与安全错误码。
- **四角色工作台**：平台运营、客户经理、企业管理员、客服；对应菜单/数据范围与接口鉴权。
- **业务闭环**：企业/产品/订单/合同/服务工单/满意度；工单创建带 `Idempotency-Key` 幂等与并发保护。
- **合同与 SLA**：合同版本、条款原文与赔付口径；服务工单超期/满意度流转。
- **Text2SQL 受限只读接口**：`POST /api/v1/agent/sql-query`，仅 `OPS_ADMIN`、仅单条 `SELECT`、AST 白名单 +
  行级权限 + 成本闸门 + 审计留痕。
- **运行异常自动检测（M8）**：定时对原始表做 `CHECKSUM TABLE` 指纹，变化后自动生成异常快照与检测 run。
- **控制台**：Vue 3 + TypeScript + Vite 前端，构建后由 `platform-app` 静态托管。

## 模块与实现

- `platform-core/`：领域模型、Mapper、SQL 解析/鉴权、查询与缓存策略、业务服务；
- `platform-app/`：唯一可部署 Spring Boot 应用（入口、双数据源、静态前端托管）；
- `frontend/`：Vue 3 + Vite 控制台；
- `sql/`：`sql/v2/` 为当前 `sentinelops_data_v2` 合成种子；`docker/mysql-init/` 负责双 schema 初始化；
- `tools/`：业务闭环、身份/安全/RBAC、幂等、压测与 sql-query 契约检查脚本；
- `monitoring/`：可选 Prometheus/Grafana 配置。

设计取舍：单应用 + 单 MySQL 实例（双 schema）+ Redis；不依赖 Nacos、独立 API 网关、RabbitMQ 或 Feign，
重点在权限、幂等、缓存/成本护栏与可审计查询链路。

## 快速开始

前置：Docker Desktop（或 Docker Engine + Compose）。

```powershell
# 1) 启动单应用 + MySQL + Redis，并初始化 v2 合成数据
docker compose up -d --build

# 2) 打开控制台 / 健康检查
#    http://localhost:8080/
#    http://localhost:8080/actuator/health
```

首次空卷初始化会灌入 `sentinelops_data_v2`（144 企业、4,173 订单、3,021 合同、13,209 工单、10 指标、260 异常）。
重建空环境时使用新的数据目录（默认 `docker-data/mysql-v4/`）或按 `docker compose down -v` 清理演示卷。

避免端口冲突或分离数据目录：

```powershell
$env:MYSQL_PORT='13306'; $env:REDIS_PORT='16379'; $env:APP_PORT='18080'
$env:QUERY_GATEWAY_DOCKER_DATA='./docker-data-v4-preview'
docker compose -p enterprise-ops-v4-preview up -d --build
```

> 数据库/Redis 默认口令只用于本地 Compose 演示；公开部署请通过环境变量替换，并关闭演示账号。

## 演示账号

口令均为 `demo-only`（仅本地合成演示）：

| 账号 | 角色 | 说明 |
|---|---|---|
| `demo_ops_admin` | `OPS_ADMIN` | 平台运营：全局查询、指标管理、审计、sql-query（唯一可调 Text2SQL 只读接口的角色） |
| `demo_manager` | `CUSTOMER_MANAGER` | 客户经理：名下企业/订单/合同/工单 |
| `demo_enterprise_admin` | `ENTERPRISE_ADMIN` | 企业管理员：本企业合同/工单 |
| `demo_service_agent` | `SERVICE_AGENT` | 客服专员：工单受理/流转/评价 |
| `ops_admin` / `ops_admin_2` | `OPS_ADMIN` | 基线运营账号 |

## 主要接口

所有 JSON 接口位于 `/api/v1`；除登录/健康检查外需要会话（登录由项目一签发）。主要分组：

- `POST /api/v1/auth/login`：登录并获取用户 token / 角色；
- `/api/v1/metrics`、`/api/v1/queries`：指标目录、受控指标查询与下钻；
- 业务工作台接口（订单、合同、服务工单、满意度、审计等）；
- `POST /api/v1/agent/sql-query`：受限只读 SQL（`OPS_ADMIN`）；
- 健康检查：`GET /actuator/health`，指标：`GET /actuator/prometheus`。

具体请求/响应以 `platform-app` Controller 与 `tools/` 下的契约检查脚本为准。

## 开发与测试

前置：JDK 17、Maven 3.9+、Node 22（本地无需启动 MySQL/Redis 即可跑单测）。

```powershell
# 后端全模块单测（含装配冒烟）
mvn -B test

# 前端
cd frontend
npm ci
npm run typecheck
npm run test -- --run
npm run build

# 可选：真实 MySQL 的集成测试
mvn -B -Pintegration -pl platform-core test
```

CI（`.github/workflows/ci.yml`）默认运行：**全模块单测 + 前端类型检查/构建**，并启用 Actions 缓存。
Compose 单应用冒烟 + 安全/RBAC/幂等/sql-query 契约检查、Testcontainers 集成测试
（`mvn -B -Pintegration -pl platform-core test`）需要本机 Docker 且首次初始化 v2 数据较重，
作为本地/发布前手动检查（脚本见 `tools/`），不在默认 PR CI 中运行。脚本里的 `ci-*-password-2026`
只是临时测试口令，不是默认生产凭据。

## 数据与重置

- `sql/v2/` 是当前合成数据种子；`sql/v1/` 仅作历史保留、不再挂载。
- 首次空卷启动自动初始化；修改/破坏数据后可重建 `mysql-v4` 卷恢复演示基线。
- 所有数据、合同与工单均为合成样本，**不要写入真实客户/员工数据**。

## 安全

- 本地演示默认口令仅用于体验；生产部署必须设置强口令、关闭演示账号并启用 HTTPS/安全 Cookie。
- 发现安全问题请勿在公开 Issue 中贴密钥或利用细节，按 [SECURITY.md](SECURITY.md) 私下联系。
- 本项目是工程演示与评测基线，未声明为生产级高可用系统。

## 许可

MIT，见 [LICENSE](LICENSE)。第三方依赖遵循各自许可证。

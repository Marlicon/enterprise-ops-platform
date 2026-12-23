# sql/v1 —— sentinelops_data_v1 冻结数据种子（D2 接管）

来源：`项目二/sentinel-ops/data/baseline_v1/`（数据侧 D1 封版包，manifest sha256
`49adac8739a871e05a721cb27f1bae8538e83cd0380d0b2e2e1c928bb5ef56c5`，见 project-two 包内 `manifest.sha256`）。
这里只放“从空 MySQL 初始化即可得到 v1 基线”的最小 SQL 种子；完整包（sqlite/原文/数据字典）
仍以项目二 `data/baseline_v1/` 为准。

| 文件 | 来源 | 说明 |
| --- | --- | --- |
| `01_business_data.sql.gz` | `baseline_v1/sql/`（sha256 原样） | 11 张业务表全量 |
| `02_contract_data.sql.gz` | `baseline_v1/sql/`（sha256 原样） | 5 张合同表 |
| `03_agent_analytics.sql.gz` | `baseline_v1/sql/`（sha256 原样） | agent_metric_daily 308,422 行 + agent_runtime_anomaly 50 行 |
| `04_gateway_metric_definitions.sql` | `04_gateway_metric_definitions.sql.gz` 解压（内容相同） | gateway_db.metric_definition 10 条 v1 指标 |
| `demo_four_role_accounts.sql` | `overlay/`（sha256 原样） | 四角色演示账号 overlay，不计入基线 |
| `sentinelops_data_v1.manifest.json` | 包内 `manifest.json` 原样 | 行数/时间跨度/校验和/口径/导入信息 |
| `sentinelops_data_v1.dq_report.json` | 包内 `dq_report.json` 原样 | SQLite DQ：157/157，`allPassed=true` |

## 初始化顺序（docker/mysql-init 与 docker-compose.yml 已固化）

1. `docker/mysql-init/00-v4-gateway.sql` → `gateway_db`：`gateway-schema.sql` + `04_gateway_metric_definitions.sql`
2. `business-schema.sql`（旧结构；v1 迁移在其上补齐）
3. `business-grants.sql`（业务账号 + 只读账号 `business_readonly`）
4. `sql/migration-sentinelops-data-v1-schema.sql`（v1 列/唯一键/5 张合同表/分析表与视图；旧卷可重复执行）
5. `sql/migration-m3-readpath-indexes.sql`（M3：`agent_metric_daily` 两个覆盖索引，幂等；旧卷也可单独执行）
6. `01_business_data` → `02_contract_data` → `03_agent_analytics`
7. `overlay/demo_four_role_accounts.sql`
8. `docker/mysql-init/10-v4-readonly-show-view.sql`（只读账号补 `SHOW VIEW`，视图 `EXPLAIN` 必需）

验证（2026-12-18，D2 正式验收）：空 `mysql-v4` 卷按上述顺序初始化后，
`python scripts/verify_data_v1_mysql.py --mysql-container enterprise-ops-platform-mysql-1`
**51/51 通过**；原始 JSON 见 `Plan/evidence/d2_verify_sentinelops_data_v1_20261218.json`。

> `sql/business-seed.sql`、`gateway-seed.sql`、`agent-*-seed.sql` 是 pre_v1 旧演示 seed，
> 已不再被 compose 挂载，仅作历史对照；请勿在 v1 卷上执行。

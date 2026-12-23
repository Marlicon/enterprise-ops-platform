# sql/v2 —— sentinelops_data_v2 冻结数据种子

来源：`项目二/sentinel-ops/data/baseline_v2/`（`manifest.json` sha256
`f0a9740c17eea3e3bd86156bc51b6564de89432d4b52898c1dd0946954840ec4`）。本目录由 `tools/build_v2_seed_sql.py` 从冻结 v2 SQLite 生成。

| 文件 | 说明 |
| --- | --- |
| `01_business_data.sql.gz` | 11 张业务表全量（先清 `ticket_idempotency`） |
| `02_contract_data.sql.gz` | 5 张合同表全量（24 文档 / 37 版本 / 5151 条款 / 259 SLA / 148 赔付档） |
| `03_agent_analytics.sql.gz` | `agent_metric_daily` 1,929,692 行 + `agent_runtime_anomaly` 260 行 |
| `04_gateway_metric_definitions.sql` | `gateway_db.metric_definition` 10 条 v2 指标定义 |
| `demo_four_role_accounts.sql` | 四角色演示账号 overlay（不计入 v2 基线 manifest） |
| `sentinelops_data_v2.manifest.json` / `dq_report.json` / `determinism_check.json` | 冻结包证据副本 |

## 初始化顺序（docker-compose.yml 已固化）

1. `docker/mysql-init/00-v4-gateway.sql` → `gateway_db`（schema + 04 指标定义）
2. `business-schema.sql` → `business-grants.sql` → `migration-sentinelops-data-v1-schema.sql` → `migration-m3-readpath-indexes.sql`
3. `01_business_data` → `02_contract_data` → `03_agent_analytics`
4. `demo_four_role_accounts.sql`
5. `docker/mysql-init/10-v4-readonly-show-view.sql`

## 重新生成

```powershell
python -X utf8 tools/build_v2_seed_sql.py
```

冻结数据只读，不在本仓库修改；v2 的 SQLite/数据字典/outcomes 仍以项目二 `data/baseline_v2/` 为准。

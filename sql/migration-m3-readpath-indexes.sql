-- M3 MySQL 读路径：agent_metric_daily 两个覆盖索引（2026-12-18）
--
-- 背景（实测慢场景，详见 Plan/8）：
--   运营平台作用域的重指标查询（active_contract_amount / ticket_backlog_count，10–30 天窗口）
--   走 idx_agent_metric_daily_metric_date(metric_id, stat_date) 定位后要逐行回表取
--   region/industry/value 再做临时表聚合。EXPLAIN ANALYZE（m3_scratch 基线）：
--     active_contract_amount 10 天按区域：~7.9k 行、13–19 ms；
--     ticket_backlog_count  7 天按区域：~9.9k 行、18–24 ms；
--     ticket_backlog_count 30 天按区域：~43k 行、77 ms。
--   而 M2 的 4 个轻场景（KPI/30 天趋势/区域热力/条件维度）只有 46–864 行，不在本优化范围内。
--
-- 方案：加两个覆盖索引让重指标分组查询走 index-only scan，避免回表。
--   idx_amd_cover_region     (metric_id, stat_date, region, industry, value)
--     → 覆盖平台作用域的 region / region×industry 分组与 value 聚合，也给 KPI/趋势/热力/条件维度查询做覆盖。
--   idx_amd_cover_enterprise (enterprise_id, metric_id, stat_date, region, industry, value)
--     → 覆盖企业管理员（enterprise_id = ?）与客户经理（enterprise_id IN 分配企业）作用域的分组查询。
--   原有两个索引保留不删（rollback 更简单；新索引是它们的前缀扩展，优化器会按成本自选）。
--
-- 回退：
--   DROP INDEX idx_amd_cover_region ON agent_metric_daily;
--   DROP INDEX idx_amd_cover_enterprise ON agent_metric_daily;
--   （回退后 run_m3_readpath_bench 应回到 Plan/evidence/m3_readpath_before_*.json 的量级）
--
-- 幂等：先查 information_schema.statistics，再做动态 DDL；空卷初始化与旧卷重复执行都安全。
SET NAMES utf8mb4;
SET @db := DATABASE();

SET @exists := (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = @db AND table_name = 'agent_metric_daily'
                  AND index_name = 'idx_amd_cover_region');
SET @ddl := IF(@exists = 0,
  'CREATE INDEX idx_amd_cover_region ON agent_metric_daily (metric_id, stat_date, region, industry, value)',
  'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @exists := (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = @db AND table_name = 'agent_metric_daily'
                  AND index_name = 'idx_amd_cover_enterprise');
SET @ddl := IF(@exists = 0,
  'CREATE INDEX idx_amd_cover_enterprise ON agent_metric_daily (enterprise_id, metric_id, stat_date, region, industry, value)',
  'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- v4 单 MySQL 初始化：创建 gateway_db，并灌入网关侧 schema 与 sentinelops_data_v2 的 10 条指标定义。
--
-- 说明：
-- - MySQL 官方入口以 MYSQL_DATABASE=business_db 执行本目录的 *.sql；本文件先切到 gateway_db，
--   跑完后下一个 .sql 仍由入口重新指定 business_db，互不影响；
-- - gateway 侧脚本挂到 /init-sql，由本文件用 SOURCE 路由到 gateway_db；不改写 sql/ 源文件；
-- - 不再灌 pre_v1 的 5 条旧指标定义（gateway-seed.sql 仅作历史，不挂载）。
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS gateway_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE gateway_db;

SOURCE /init-sql/gateway-schema.sql;
SOURCE /init-sql/04_gateway_metric_definitions.sql;
SOURCE /init-sql/05-m6-sqlquery-audit.sql;
SOURCE /init-sql/06-m8-anomaly-detection.sql;

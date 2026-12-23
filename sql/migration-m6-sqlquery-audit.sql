-- M6：Text2SQL 受限只读 SQL 接口（/api/v1/agent/sql-query）专用审计表（gateway_db）。
-- 与既有 query_audit 分开：sql-query 需要记录 queryId、命中表、truncated、原始/规范化 SQL、错误 reason。
-- 幂等：CREATE TABLE IF NOT EXISTS；可重复执行。
USE gateway_db;

CREATE TABLE IF NOT EXISTS sql_query_audit (
    query_id VARCHAR(64) NOT NULL PRIMARY KEY,
    request_id VARCHAR(128) NULL,
    tenant_id VARCHAR(64) NULL,
    caller VARCHAR(128) NULL,
    role VARCHAR(64) NULL,
    actor_id VARCHAR(64) NULL,
    raw_sql TEXT NULL,
    normalized_sql TEXT NULL,
    tables_hit VARCHAR(512) NULL,
    row_count INT NULL,
    truncated TINYINT(1) NULL,
    execution_ms BIGINT NULL,
    status VARCHAR(16) NOT NULL,              -- PASS / REJECTED / DENIED / TIMEOUT / FAILED
    error_reason VARCHAR(64) NULL,            -- SQL_* 机器码（成功为 NULL）
    error_message VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_sqa_request (request_id),
    KEY idx_sqa_created (created_at),
    KEY idx_sqa_status (status, error_reason)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

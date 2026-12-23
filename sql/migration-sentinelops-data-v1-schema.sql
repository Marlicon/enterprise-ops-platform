-- sentinelops_data_v1 schema 升级（2026-12-18，D2）
-- 适用：项目一既有 business_db 数据卷（旧卷）或按旧 business-schema.sql 初始化的库。
-- 做法：补 marketing_campaign.region、补 service_contract.order_id 唯一键、创建派生分析表与合同结构化表。
-- 数据导入见项目二 data/baseline_v1/sql/01..03；先跑本文件，再导入数据。
-- 本文件只改结构、不清数据；对同一旧卷重复执行安全（列/唯一键先查 information_schema；CREATE IF NOT EXISTS）。
SET NAMES utf8mb4;

-- 1) marketing_campaign.region（活动按区域投放；v1 新列，DQ-06 的活动同区域校验需要）
SET @v1_has_region := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'marketing_campaign' AND COLUMN_NAME = 'region'
);
SET @v1_sql := IF(@v1_has_region = 0,
  'ALTER TABLE marketing_campaign ADD COLUMN region VARCHAR(100) NOT NULL DEFAULT "" AFTER campaign_type',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;

-- 6) 旧双容器 live 库：只读账号原本只有 SELECT，EXPLAIN 查询 agent_metric_daily_dim 视图需要 SHOW VIEW。
--    新 v4 单 MySQL 初始化已由 docker/mysql-init/10-v4-readonly-show-view.sql 授予；这里给旧卷补齐，幂等。
SET @v1_has_readonly := (SELECT COUNT(*) FROM mysql.user WHERE user = 'business_readonly' AND host = '%');
SET @v1_sql := IF(@v1_has_readonly > 0,
  "GRANT SHOW VIEW ON business_db.* TO 'business_readonly'@'%'",
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;
SET @v1_has_region_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'marketing_campaign' AND INDEX_NAME = 'idx_campaign_region_status_time'
);
SET @v1_sql := IF(@v1_has_region_idx = 0,
  'ALTER TABLE marketing_campaign ADD KEY idx_campaign_region_status_time (region, status, start_at, end_at)',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;

-- 2) service_contract.order_id 唯一：已批准订单↔合同 1:1 由库约束兜底
SET @v1_has_order_uk := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'service_contract' AND INDEX_NAME = 'uk_contract_order'
);
SET @v1_sql := IF(@v1_has_order_uk = 0,
  'ALTER TABLE service_contract ADD UNIQUE KEY uk_contract_order (order_id)',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;

-- 2b) 旧卷早于当前 business-schema.sql，补 sales_order/service_ticket 的乐观锁 version 列
SET @v1_has_so_version := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sales_order' AND COLUMN_NAME = 'version'
);
SET @v1_sql := IF(@v1_has_so_version = 0,
  'ALTER TABLE sales_order ADD COLUMN version INT NOT NULL DEFAULT 0 AFTER total_amount',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;
SET @v1_has_ticket_version := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'service_ticket' AND COLUMN_NAME = 'version'
);
SET @v1_sql := IF(@v1_has_ticket_version = 0,
  'ALTER TABLE service_ticket ADD COLUMN version INT NOT NULL DEFAULT 0 AFTER status',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;

-- 3) 派生分析数据集（同 sql/migration-add-agent-analytics.sql；此前未应用到旧卷）
CREATE TABLE IF NOT EXISTS agent_metric_daily (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    enterprise_id BIGINT NOT NULL,
    metric_id VARCHAR(64) NOT NULL,
    stat_date DATE NOT NULL,
    region VARCHAR(64) NULL,
    industry VARCHAR(100) NULL,
    category VARCHAR(64) NULL,
    product_code VARCHAR(64) NULL,
    campaign_id BIGINT NULL,
    priority VARCHAR(32) NULL,
    assignee_id BIGINT NULL,
    value DECIMAL(18,4) NOT NULL,
    anomaly_case_id VARCHAR(64) NULL,
    KEY idx_agent_metric_daily_metric_date (metric_id, stat_date),
    KEY idx_agent_metric_daily_enterprise (enterprise_id, metric_id, stat_date),
    KEY idx_agent_metric_daily_region (region, metric_id, stat_date),
    KEY idx_agent_metric_daily_case (anomaly_case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE OR REPLACE VIEW agent_metric_daily_dim AS
SELECT id, enterprise_id, metric_id, stat_date, region, industry, category,
       product_code AS product, campaign_id AS campaign, priority, assignee_id, value,
       anomaly_case_id
FROM agent_metric_daily;

CREATE TABLE IF NOT EXISTS agent_runtime_anomaly (
    case_id VARCHAR(64) PRIMARY KEY,
    enterprise_id BIGINT NOT NULL DEFAULT 0,
    detected_at DATETIME NOT NULL,
    window_start DATETIME NOT NULL,
    window_end DATETIME NOT NULL,
    metric_id VARCHAR(64) NOT NULL,
    metric_name VARCHAR(128) NOT NULL,
    scope_json JSON NOT NULL,
    observed_value DECIMAL(18,4) NULL,
    baseline_value DECIMAL(18,4) NULL,
    deviation_ratio DECIMAL(18,4) NULL,
    zscore DECIMAL(18,4) NULL,
    symptom_text TEXT NOT NULL,
    KEY idx_agent_runtime_anomaly_enterprise (enterprise_id, detected_at),
    KEY idx_agent_runtime_anomaly_metric (metric_id, window_end)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 工单创建幂等表：旧卷可能缺（business-schema.sql 已有定义）；v1 导入前确保存在并由导入脚本清空。
CREATE TABLE IF NOT EXISTS ticket_idempotency (
    actor_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    ticket_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_id, idempotency_key),
    KEY idx_ticket_idempotency_ticket (ticket_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 4) 合同数据表（只读数据；项目一不建合同上传/编辑后台）
CREATE TABLE IF NOT EXISTS contract_document (
    document_id VARCHAR(64) NOT NULL,
    contract_no VARCHAR(64) NOT NULL,
    enterprise_id BIGINT NOT NULL,
    customer_name VARCHAR(200) NOT NULL,
    doc_type VARCHAR(16) NOT NULL,
    confidentiality VARCHAR(16) NOT NULL,
    tenant VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY (document_id),
    UNIQUE KEY uk_contract_document_no (contract_no),
    KEY idx_contract_document_enterprise (enterprise_id),
    CONSTRAINT fk_contract_document_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    CONSTRAINT fk_contract_document_contract FOREIGN KEY (contract_no) REFERENCES service_contract (contract_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS contract_version (
    version_id VARCHAR(64) NOT NULL,
    document_id VARCHAR(64) NOT NULL,
    contract_no VARCHAR(64) NOT NULL,
    version VARCHAR(16) NOT NULL,
    doc_type VARCHAR(16) NOT NULL,
    effective_from DATE NOT NULL,
    effective_to DATE NOT NULL,
    page_count INT NOT NULL,
    source_path VARCHAR(512) NOT NULL,
    source_name VARCHAR(255) NOT NULL,
    sha256 CHAR(64) NOT NULL,
    tables_json JSON NULL,
    PRIMARY KEY (version_id),
    UNIQUE KEY uk_contract_version_sha256 (sha256),
    UNIQUE KEY uk_contract_version_no (contract_no, version),
    KEY idx_contract_version_document (document_id),
    KEY idx_contract_version_effective (contract_no, effective_from),
    CONSTRAINT fk_contract_version_document FOREIGN KEY (document_id) REFERENCES contract_document (document_id),
    CONSTRAINT fk_contract_version_contract FOREIGN KEY (contract_no) REFERENCES service_contract (contract_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS contract_clause (
    clause_id VARCHAR(128) NOT NULL,
    version_id VARCHAR(64) NOT NULL,
    clause_no VARCHAR(32) NOT NULL,
    article_no INT NOT NULL,
    article_title VARCHAR(200) NOT NULL,
    text TEXT NOT NULL,
    page INT NOT NULL,
    sort_key INT NOT NULL,
    raw_label VARCHAR(64) NOT NULL,
    confidence DECIMAL(5,4) NOT NULL,
    PRIMARY KEY (clause_id),
    UNIQUE KEY uk_contract_clause_no (version_id, clause_no),
    KEY idx_contract_clause_sort (version_id, sort_key),
    CONSTRAINT fk_contract_clause_version FOREIGN KEY (version_id) REFERENCES contract_version (version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS contract_sla_term (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contract_no VARCHAR(64) NOT NULL,
    version_id VARCHAR(64) NOT NULL,
    term_code VARCHAR(64) NOT NULL,
    term_name VARCHAR(100) NOT NULL,
    value_text VARCHAR(64) NOT NULL,
    value_num DECIMAL(12,2) NOT NULL,
    unit VARCHAR(32) NOT NULL,
    cycle VARCHAR(32) NOT NULL,
    source_clause_no VARCHAR(32) NOT NULL,
    source_page INT NOT NULL,
    source_version_id VARCHAR(64) NOT NULL,
    UNIQUE KEY uk_contract_sla_version_term (version_id, term_code),
    KEY idx_contract_sla_contract (contract_no),
    KEY idx_contract_sla_source (source_version_id),
    CONSTRAINT fk_contract_sla_version FOREIGN KEY (version_id) REFERENCES contract_version (version_id),
    CONSTRAINT fk_contract_sla_source_version FOREIGN KEY (source_version_id) REFERENCES contract_version (version_id),
    CONSTRAINT fk_contract_sla_contract FOREIGN KEY (contract_no) REFERENCES service_contract (contract_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS contract_penalty_tier (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contract_no VARCHAR(64) NOT NULL,
    version_id VARCHAR(64) NOT NULL,
    tier_order INT NOT NULL,
    availability_min DECIMAL(6,2) NOT NULL,
    availability_max DECIMAL(6,2) NOT NULL,
    lower_inclusive TINYINT(1) NOT NULL,
    upper_inclusive TINYINT(1) NOT NULL,
    reduction_pct DECIMAL(5,2) NOT NULL,
    note VARCHAR(255) NOT NULL,
    range_label VARCHAR(64) NOT NULL,
    source_page INT NOT NULL,
    source_version_id VARCHAR(64) NOT NULL,
    UNIQUE KEY uk_contract_penalty_version_tier (version_id, tier_order),
    KEY idx_contract_penalty_contract (contract_no),
    KEY idx_contract_penalty_source (source_version_id),
    CONSTRAINT fk_contract_penalty_version FOREIGN KEY (version_id) REFERENCES contract_version (version_id),
    CONSTRAINT fk_contract_penalty_source_version FOREIGN KEY (source_version_id) REFERENCES contract_version (version_id),
    CONSTRAINT fk_contract_penalty_contract FOREIGN KEY (contract_no) REFERENCES service_contract (contract_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 5) sales_order 业务窗口/状态索引（已存在的索引跳过；重复执行时 CREATE INDEX 需先查）
SET @v1_has_so_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sales_order' AND INDEX_NAME = 'idx_order_status_ordered'
);
SET @v1_sql := IF(@v1_has_so_idx = 0,
  'ALTER TABLE sales_order ADD KEY idx_order_status_ordered (status, ordered_at, enterprise_id)',
  'SELECT 1');
PREPARE v1_stmt FROM @v1_sql; EXECUTE v1_stmt; DEALLOCATE PREPARE v1_stmt;

-- 已有数据卷升级：创建派生分析数据集表、维度视图和运行态异常表（幂等）。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS agent_metric_daily (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    enterprise_id BIGINT NOT NULL DEFAULT 0,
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
    KEY idx_agent_metric_daily_enterprise (enterprise_id, metric_id, stat_date)
);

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
    KEY idx_agent_runtime_anomaly_enterprise (enterprise_id, detected_at)
);

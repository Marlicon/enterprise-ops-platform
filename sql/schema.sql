CREATE TABLE IF NOT EXISTS metric_definition (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    domain VARCHAR(128) NOT NULL,
    metric_name VARCHAR(128) NOT NULL,
    business_definition TEXT NOT NULL,
    grain VARCHAR(128) NOT NULL,
    time_dimension VARCHAR(128) NOT NULL,
    sql_template TEXT NOT NULL,
    allowed_dimensions JSON NOT NULL,
    allowed_filters JSON NOT NULL,
    owner VARCHAR(128) NOT NULL,
    version INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_metric_name (metric_name),
    KEY idx_metric_status (status)
);

CREATE TABLE IF NOT EXISTS metric_snapshot (
    id CHAR(36) PRIMARY KEY,
    metric_id BIGINT NOT NULL,
    version INT NOT NULL,
    data_checksum CHAR(64) NOT NULL,
    row_count BIGINT NOT NULL,
    result_json JSON NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_snapshot_metric_version (metric_id, version),
    CONSTRAINT fk_snapshot_metric FOREIGN KEY (metric_id) REFERENCES metric_definition (id)
);

CREATE TABLE IF NOT EXISTS query_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(128) NOT NULL,
    caller VARCHAR(128) NOT NULL,
    metric_id BIGINT NULL,
    sql_executed TEXT NULL,
    candidate_sql TEXT NULL,
    verdict VARCHAR(32) NOT NULL,
    blocked_reason VARCHAR(512) NULL,
    scan_rows BIGINT NULL,
    cost_ms BIGINT NULL,
    snapshot_id CHAR(36) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_audit_request (request_id),
    KEY idx_audit_tenant_created (tenant_id, created_at),
    KEY idx_audit_metric_created (metric_id, created_at)
);

-- 应用需查询业务表并写入订单、合同、工单及审计，不需要 DROP/ALTER/DELETE。
REVOKE ALL PRIVILEGES ON query_gateway.* FROM 'enterprise_ops_app'@'%';
GRANT SELECT, INSERT, UPDATE ON query_gateway.* TO 'enterprise_ops_app'@'%';

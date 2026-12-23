-- 网关库初始化脚本（微服务部署）。
-- 只在 gateway_db 容器执行，包含指标定义、指标快照、查询审计三张网关自有表。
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

-- 异步导出任务：状态机 PENDING/RUNNING/DONE/FAILED；request_key 保证重复提交幂等。
CREATE TABLE IF NOT EXISTS export_task (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_key VARCHAR(128) NOT NULL,
    task_type VARCHAR(64) NOT NULL,      -- ENTERPRISE / ORDER / TICKET / AUDIT
    params_json TEXT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    row_count BIGINT NOT NULL DEFAULT 0,
    error_msg VARCHAR(512) NULL,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_export_request (request_key),
    KEY idx_export_status (status, created_at)
);

-- 操作 / 登录日志 + 站内待办：统一日志通道。待办不是独立业务表，而是本表上按
-- owner_user_id + read_status 的查询视图；dedup_key 保证重复扫描 / 重放不产生第二条。
CREATE TABLE IF NOT EXISTS operation_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_type VARCHAR(64) NOT NULL,      -- LOGIN / OPERATION / TICKET_ASSIGN / SLA_DEADLINE / ORDER_VERDICT / CONTRACT_EXPIRY
    actor_id BIGINT NULL,                  -- 操作发起者
    owner_user_id BIGINT NULL,             -- 待办接收人；非待办事件为 NULL
    summary VARCHAR(512) NOT NULL,
    detail_json JSON NULL,
    read_status TINYINT NOT NULL DEFAULT 0, -- 0=未读 1=已读；非待办事件恒为 1
    dedup_key VARCHAR(128) NULL,           -- 待办幂等键；有值时唯一
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_log_dedup (dedup_key),
    KEY idx_log_owner_read (owner_user_id, read_status, created_at),
    KEY idx_log_type_created (event_type, created_at)
);

-- 数据字典：集中管理状态 / 分类 / 优先级等枚举值，避免字符串常量散落代码。
CREATE TABLE IF NOT EXISTS sys_dict (
    dict_type VARCHAR(64) NOT NULL,
    dict_code VARCHAR(64) NOT NULL,
    dict_label VARCHAR(128) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    enabled TINYINT NOT NULL DEFAULT 1,
    PRIMARY KEY (dict_type, dict_code)
);

-- 参数配置：限流 / 成本等阈值，支持动态生效与灰度回滚（旧值留在变更审计）。
CREATE TABLE IF NOT EXISTS sys_config (
    config_key VARCHAR(128) PRIMARY KEY,
    config_value VARCHAR(512) NOT NULL,
    version INT NOT NULL DEFAULT 1,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

-- 配置 / 字典变更审计：记录变更前值，支持按版本回放历史口径。
CREATE TABLE IF NOT EXISTS config_change_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    namespace VARCHAR(32) NOT NULL,  -- CONFIG / DICT / METRIC
    object_key VARCHAR(128) NOT NULL,
    old_value TEXT NULL,
    new_value TEXT NULL,
    version INT NOT NULL,
    operator VARCHAR(128) NOT NULL,
    changed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_change_object (namespace, object_key, version)
);

-- 本地消息表（outbox）：所有异步落地先写本表，再由 relay 投递 RabbitMQ；
-- 生产者宕机时消息仍在库里，消费端按 message_key 幂等。
CREATE TABLE IF NOT EXISTS async_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    message_key VARCHAR(128) NOT NULL,        -- 业务唯一键，幂等基石
    routing_key VARCHAR(64) NOT NULL,         -- audit.record / export.task / sla.scan
    payload_json TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING', -- PENDING / SENT / DEAD
    attempts INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP NULL,
    last_error VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_message_key (message_key),
    KEY idx_message_status_retry (status, next_retry_at)
);

GRANT SELECT, INSERT, UPDATE ON gateway_db.* TO 'enterprise_ops_app'@'%';

-- 已有数据卷升级：补齐工单创建幂等表（幂等，可重复执行）。
-- 新初始化的库由 business-schema.sql 自动包含。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_idempotency (
    actor_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    ticket_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_id, idempotency_key),
    KEY idx_ticket_idempotency_ticket (ticket_id)
);

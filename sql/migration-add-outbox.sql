-- 已有数据卷升级：异步通道统一到本地消息表 + RabbitMQ（新初始化的库已包含）。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS async_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    message_key VARCHAR(128) NOT NULL,
    routing_key VARCHAR(64) NOT NULL,
    payload_json TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP NULL,
    last_error VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_message_key (message_key),
    KEY idx_message_status_retry (status, next_retry_at)
);

GRANT SELECT, INSERT, UPDATE ON gateway_db.* TO 'enterprise_ops_app'@'%';

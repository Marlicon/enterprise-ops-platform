-- M8（2026-12-21）：运行异常实时检测的结果存储（gateway_db）。
--
-- 背景：v1 的 agent_runtime_anomaly 是数据侧在生成基线时预计算好的 50 条案例，只读展示；
-- 用户要求“运行异常”由系统在运行时从原始业务数据里自动检测，检测结果落库冻结，原始数据
-- 改动后按周期自动重跑，不需要手工执行扫描脚本。本迁移新增三张表，检测服务（app 内定时任务）
-- 直接对 business_db 原始表（工单/满意度/订单/合同/企业）做统计扫描，把每次结果写到这里；
-- 原始 agent_runtime_anomaly 表保留（数据基线/QA/项目二 ground truth 对照），不被改写。
--
-- 幂等：CREATE TABLE IF NOT EXISTS；可重复执行。
USE gateway_db;

CREATE TABLE IF NOT EXISTS anomaly_detection_state (
    id TINYINT NOT NULL PRIMARY KEY,
    latest_run_id VARCHAR(64) NULL,
    last_status VARCHAR(16) NOT NULL DEFAULT 'NEVER',        -- NEVER / SUCCESS / FAILED
    last_fingerprint VARCHAR(64) NULL,                        -- 原始表 CHECKSUM 的 SHA-256
    last_checked_at DATETIME(3) NULL,                         -- 最近一次周期检查时间
    last_started_at DATETIME(3) NULL,
    last_finished_at DATETIME(3) NULL,
    last_cases_count INT NULL,
    last_candidates_count INT NULL,
    last_error VARCHAR(500) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS anomaly_detection_run (
    run_id VARCHAR(64) NOT NULL PRIMARY KEY,
    trigger_type VARCHAR(16) NOT NULL,                        -- SCHEDULED / MANUAL
    status VARCHAR(16) NOT NULL,                              -- SUCCESS
    data_fingerprint VARCHAR(64) NOT NULL,
    data_as_of DATE NOT NULL,
    window_start DATE NOT NULL,
    window_end DATE NOT NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NOT NULL,
    duration_ms BIGINT NOT NULL,
    cases_count INT NOT NULL,
    candidates_count INT NOT NULL DEFAULT 0,
    message VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_adr_finished (finished_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS anomaly_detection_case (
    run_id VARCHAR(64) NOT NULL,
    case_id VARCHAR(64) NOT NULL,
    family VARCHAR(64) NOT NULL,
    enterprise_id BIGINT NOT NULL DEFAULT 0,                  -- 平台级异常=0（当前检测均为平台范围）
    metric_id VARCHAR(64) NOT NULL,
    metric_name VARCHAR(128) NOT NULL,
    detected_at DATETIME NOT NULL,                            -- 运行时检出时间（Asia/Shanghai）
    window_start DATETIME NOT NULL,
    window_end DATETIME NOT NULL,
    scope_json JSON NOT NULL,
    observed_value DECIMAL(20,4) NULL,
    baseline_value DECIMAL(20,4) NULL,
    deviation_ratio DECIMAL(20,4) NULL,
    zscore DECIMAL(18,4) NULL,
    symptom_text TEXT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (run_id, case_id),
    KEY idx_adc_run_detected (run_id, detected_at),
    KEY idx_adc_run_deviation (run_id, deviation_ratio),
    KEY idx_adc_family (family)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 应用账号（enterprise_ops_app）默认只有 gateway_db 的 SELECT/INSERT/UPDATE（见 gateway-schema.sql）。
-- 自动检测需要清理过旧的 run 快照（保留最近 keep-runs 次），这里只对两张检测结果表补 DELETE 权限。
-- 必须在两张表创建之后授权：空卷初始化时对不存在的表 GRANT 会报 ERROR 1146。
GRANT DELETE ON gateway_db.anomaly_detection_run TO 'enterprise_ops_app'@'%';
GRANT DELETE ON gateway_db.anomaly_detection_case TO 'enterprise_ops_app'@'%';
FLUSH PRIVILEGES;

INSERT IGNORE INTO anomaly_detection_state (id, last_status) VALUES (1, 'NEVER');

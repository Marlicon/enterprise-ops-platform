-- 已有数据卷升级：新增服务间只读凭证 svc_report（SERVICE_ACCOUNT）。
-- 新初始化的库由 business-seed.sql 自动包含，本脚本仅用于旧卷幂等补齐。
SET NAMES utf8mb4;

INSERT IGNORE INTO user_account
    (id, enterprise_id, username, display_name, password_hash)
VALUES
    (6, 1, 'svc_report', '报表服务凭证', '{noop}demo-only');

INSERT IGNORE INTO user_role (user_id, role_code)
VALUES (6, 'SERVICE_ACCOUNT');

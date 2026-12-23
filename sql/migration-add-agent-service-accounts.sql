-- 已有数据卷升级：新增 Agent 后台读写分离服务账号（幂等，可重复执行）。
SET NAMES utf8mb4;

INSERT IGNORE INTO user_account
    (id, enterprise_id, username, display_name, password_hash)
VALUES
    (7, 1, 'svc_agent_reader', 'Agent 只读服务凭证', '{noop}demo-only'),
    (8, 1, 'svc_agent_writer', 'Agent 工单写入凭证', '{noop}demo-only');

INSERT IGNORE INTO user_role (user_id, role_code)
VALUES
    (7, 'AGENT_READER'),
    (8, 'AGENT_WRITER');

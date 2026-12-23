-- 仅用于本地演示和测试的模拟数据，不包含真实客户信息。
-- 必须显式指定连接字符集：MySQL Docker 入口脚本默认用 latin1 客户端导入，
-- 若不设置，本文件中的中文会被按 latin1 解读后存入 utf8mb4 列，形成双重编码乱码。
SET NAMES utf8mb4;

INSERT IGNORE INTO enterprise_customer
    (id, enterprise_name, credit_code, industry, region)
VALUES
    (1, '星河科技有限公司', 'DEMO-ENT-001', '软件和信息服务', '华东'),
    (2, '远航物流有限公司', 'DEMO-ENT-002', '现代物流', '华南');

INSERT IGNORE INTO user_account
    (id, enterprise_id, username, display_name, password_hash)
VALUES
    (1, NULL, 'ops_admin', '运营管理员', '{noop}demo-only'),
    (2, NULL, 'manager_zhang', '张客户经理', '{noop}demo-only'),
    (3, 1, 'xinghe_admin', '星河企业管理员', '{noop}demo-only'),
    (4, 2, 'yuanhang_admin', '远航企业管理员', '{noop}demo-only'),
    (5, NULL, 'service_agent', '客服专员', '{noop}demo-only'),
    -- 服务间调用凭证：只读角色 SERVICE_ACCOUNT，限定在星河科技租户内。
    (6, 1, 'svc_report', '报表服务凭证', '{noop}demo-only'),
    -- Agent 后台服务凭证：读写分离，均限定在星河科技租户内。
    (7, 1, 'svc_agent_reader', 'Agent 只读服务凭证', '{noop}demo-only'),
    (8, 1, 'svc_agent_writer', 'Agent 工单写入凭证', '{noop}demo-only');

INSERT IGNORE INTO user_role (user_id, role_code)
VALUES
    (1, 'OPS_ADMIN'),
    (2, 'CUSTOMER_MANAGER'),
    (3, 'ENTERPRISE_ADMIN'),
    (4, 'ENTERPRISE_ADMIN'),
    (5, 'SERVICE_AGENT'),
    (6, 'SERVICE_ACCOUNT'),
    (7, 'AGENT_READER'),
    (8, 'AGENT_WRITER');

INSERT IGNORE INTO customer_manager_assignment (enterprise_id, manager_id)
VALUES (1, 2), (2, 2);

INSERT IGNORE INTO product_package
    (id, product_code, product_name, description, billing_cycle, monthly_price)
VALUES
    (1, 'CLOUD-BASE', '企业云基础版', '适合中小企业的云主机与基础安全服务', 'MONTHLY', 1999.00),
    (2, 'IOT-FLEET', '物联网设备管理包', '面向物流车队的设备连接与运营分析服务', 'MONTHLY', 3999.00);

INSERT IGNORE INTO marketing_campaign
    (id, campaign_name, campaign_type, discount_rate, start_at, end_at, status, created_by)
VALUES
    (1, '年末企业上云活动', 'DISCOUNT', 0.90, '2026-11-01 00:00:00', '2026-12-31 23:59:59', 'ACTIVE', 1);

INSERT IGNORE INTO sales_lead
    (id, enterprise_id, manager_id, source, contact_name, contact_phone, stage, next_follow_up_at)
VALUES
    (1, 1, 2, 'WEB_CAMPAIGN', '李经理', '13800000001', 'QUALIFIED', '2026-11-20 10:00:00'),
    (2, 2, 2, 'PARTNER', '王经理', '13800000002', 'PROPOSAL', '2026-11-21 14:00:00');

INSERT IGNORE INTO sales_order
    (id, order_no, enterprise_id, product_id, manager_id, campaign_id, quantity, total_amount, status)
VALUES
    (1, 'SO-DEMO-0001', 1, 1, 2, 1, 10, 17991.00, 'APPROVED'),
    (2, 'SO-DEMO-0002', 2, 2, 2, NULL, 20, 79980.00, 'PENDING_APPROVAL');

INSERT IGNORE INTO service_contract
    (id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status)
VALUES
    (1, 'CT-DEMO-0001', 1, 1, '2026-11-01', '2027-10-31', 215892.00, 'ACTIVE');

INSERT IGNORE INTO service_ticket
    (id, ticket_no, enterprise_id, created_by, assignee_id, category, priority, title,
     description, status, sla_deadline)
VALUES
    (1, 'TK-DEMO-0001', 1, 3, 5, 'CLOUD', 'HIGH', '云主机访问异常',
     '企业管理员反馈部分云主机无法访问。', 'IN_PROGRESS', '2026-11-18 18:00:00'),
    (2, 'TK-DEMO-0002', 2, 4, 5, 'IOT', 'NORMAL', '设备在线率下降',
     '物流设备管理页面显示在线率异常。', 'OPEN', '2026-11-19 18:00:00');

INSERT IGNORE INTO ticket_satisfaction (ticket_id, score, comment)
VALUES (1, 4, '处理及时，等待最终修复结果。');

-- 扩充前端演示分页与筛选场景；ID 从 100 起，重复执行安全。
INSERT IGNORE INTO sales_order
    (id, order_no, enterprise_id, product_id, manager_id, campaign_id, quantity, total_amount, status, ordered_at)
VALUES
    (100, 'SO-DEMO-0100', 1, 1, 2, 1, 5, 8995.00, 'PENDING_APPROVAL', '2026-11-01 09:00:00'),
    (101, 'SO-DEMO-0101', 2, 2, 2, NULL, 8, 31992.00, 'APPROVED', '2026-11-01 10:30:00'),
    (102, 'SO-DEMO-0102', 1, 2, 2, 1, 3, 10797.00, 'APPROVED', '2026-11-02 11:00:00'),
    (103, 'SO-DEMO-0103', 2, 1, 2, NULL, 12, 23988.00, 'REJECTED', '2026-11-02 14:00:00'),
    (104, 'SO-DEMO-0104', 1, 1, 2, 1, 6, 10794.00, 'APPROVED', '2026-11-03 09:20:00'),
    (105, 'SO-DEMO-0105', 2, 2, 2, NULL, 10, 39990.00, 'PENDING_APPROVAL', '2026-11-03 15:10:00'),
    (106, 'SO-DEMO-0106', 1, 2, 2, 1, 4, 14396.00, 'APPROVED', '2026-11-04 10:00:00'),
    (107, 'SO-DEMO-0107', 2, 1, 2, NULL, 7, 13993.00, 'APPROVED', '2026-11-05 13:15:00'),
    (108, 'SO-DEMO-0108', 1, 1, 2, 1, 9, 16191.00, 'PENDING_APPROVAL', '2026-11-06 09:40:00'),
    (109, 'SO-DEMO-0109', 2, 2, 2, NULL, 2, 7998.00, 'REJECTED', '2026-11-06 16:20:00'),
    (110, 'SO-DEMO-0110', 1, 2, 2, 1, 11, 39589.00, 'APPROVED', '2026-11-07 10:45:00'),
    (111, 'SO-DEMO-0111', 2, 1, 2, NULL, 15, 29985.00, 'PENDING_APPROVAL', '2026-11-08 11:30:00'),
    (112, 'SO-DEMO-0112', 1, 1, 2, 1, 3, 5397.00, 'APPROVED', '2026-11-09 08:50:00'),
    (113, 'SO-DEMO-0113', 2, 2, 2, NULL, 5, 19995.00, 'APPROVED', '2026-11-10 12:00:00'),
    (114, 'SO-DEMO-0114', 1, 2, 2, 1, 7, 25193.00, 'REJECTED', '2026-11-10 15:00:00'),
    (115, 'SO-DEMO-0115', 2, 1, 2, NULL, 4, 7996.00, 'APPROVED', '2026-11-11 09:15:00'),
    (116, 'SO-DEMO-0116', 1, 1, 2, 1, 13, 23387.00, 'PENDING_APPROVAL', '2026-11-12 10:10:00'),
    (117, 'SO-DEMO-0117', 2, 2, 2, NULL, 6, 23994.00, 'APPROVED', '2026-11-12 14:40:00'),
    (118, 'SO-DEMO-0118', 1, 2, 2, 1, 8, 28792.00, 'APPROVED', '2026-11-13 11:20:00'),
    (119, 'SO-DEMO-0119', 2, 1, 2, NULL, 10, 19990.00, 'PENDING_APPROVAL', '2026-11-14 09:00:00'),
    (120, 'SO-DEMO-0120', 1, 1, 2, 1, 2, 3598.00, 'APPROVED', '2026-11-15 13:00:00'),
    (121, 'SO-DEMO-0121', 2, 2, 2, NULL, 9, 35991.00, 'REJECTED', '2026-11-15 16:10:00'),
    (122, 'SO-DEMO-0122', 1, 2, 2, 1, 5, 17995.00, 'APPROVED', '2026-11-16 10:30:00'),
    (123, 'SO-DEMO-0123', 2, 1, 2, NULL, 6, 11994.00, 'PENDING_APPROVAL', '2026-11-17 11:10:00'),
    (124, 'SO-DEMO-0124', 1, 1, 2, 1, 14, 25186.00, 'APPROVED', '2026-11-18 09:25:00'),
    (125, 'SO-DEMO-0125', 2, 2, 2, NULL, 3, 11997.00, 'APPROVED', '2026-11-18 15:30:00'),
    (126, 'SO-DEMO-0126', 1, 2, 2, 1, 10, 35990.00, 'PENDING_APPROVAL', '2026-11-19 10:00:00'),
    (127, 'SO-DEMO-0127', 2, 1, 2, NULL, 5, 9995.00, 'APPROVED', '2026-11-20 09:10:00');

INSERT IGNORE INTO service_contract
    (id, contract_no, order_id, enterprise_id, start_date, end_date, amount, status)
VALUES
    (100, 'CT-DEMO-0100', 100, 1, '2026-11-01', '2027-10-31', 107940.00, 'ACTIVE'),
    (101, 'CT-DEMO-0101', 101, 2, '2026-11-01', '2027-04-30', 191952.00, 'ACTIVE'),
    (102, 'CT-DEMO-0102', 102, 1, '2026-11-02', '2027-11-01', 129564.00, 'ACTIVE'),
    (103, 'CT-DEMO-0103', 103, 2, '2026-11-02', '2026-11-30', 23988.00, 'EXPIRED'),
    (104, 'CT-DEMO-0104', 104, 1, '2026-11-03', '2027-02-28', 64764.00, 'ACTIVE'),
    (105, 'CT-DEMO-0105', 105, 2, '2026-11-03', '2027-12-31', 479880.00, 'ACTIVE'),
    (106, 'CT-DEMO-0106', 106, 1, '2026-11-04', '2027-08-31', 172752.00, 'ACTIVE'),
    (107, 'CT-DEMO-0107', 107, 2, '2026-11-05', '2027-01-31', 41979.00, 'ACTIVE'),
    (108, 'CT-DEMO-0108', 108, 1, '2026-11-06', '2026-12-31', 32382.00, 'EXPIRED'),
    (109, 'CT-DEMO-0110', 110, 1, '2026-11-07', '2027-09-30', 475068.00, 'ACTIVE'),
    (110, 'CT-DEMO-0113', 113, 2, '2026-11-10', '2027-10-31', 239940.00, 'ACTIVE'),
    (111, 'CT-DEMO-0115', 115, 2, '2026-11-11', '2027-05-31', 95952.00, 'ACTIVE'),
    (112, 'CT-DEMO-0117', 117, 2, '2026-11-12', '2027-11-30', 287928.00, 'ACTIVE'),
    (113, 'CT-DEMO-0120', 120, 1, '2026-11-15', '2026-12-15', 10794.00, 'EXPIRED');

INSERT IGNORE INTO service_ticket
    (id, ticket_no, enterprise_id, created_by, assignee_id, category, priority, title, description, status, sla_deadline, resolved_at, created_at)
VALUES
    (100, 'TK-DEMO-0100', 1, 3, 5, 'CLOUD', 'HIGH', '云主机扩容申请', '需要扩容生产环境计算资源。', 'OPEN', '2026-11-18 18:00:00', NULL, '2026-11-01 09:00:00'),
    (101, 'TK-DEMO-0101', 2, 4, 5, 'IOT', 'NORMAL', '设备批量离线', '仓储设备出现批量离线。', 'IN_PROGRESS', '2026-11-19 18:00:00', NULL, '2026-11-02 10:00:00'),
    (102, 'TK-DEMO-0102', 1, 3, 5, 'NETWORK', 'URGENT', '专线抖动告警', '企业专线连接不稳定。', 'RESOLVED', '2026-11-06 18:00:00', '2026-11-07 12:00:00', '2026-11-03 11:00:00'),
    (103, 'TK-DEMO-0103', 2, 4, 5, 'ACCOUNT', 'LOW', '新增操作员账号', '申请新增业务操作员。', 'CLOSED', '2026-11-08 18:00:00', '2026-11-08 16:00:00', '2026-11-04 14:00:00'),
    (104, 'TK-DEMO-0104', 1, 3, 5, 'CLOUD', 'NORMAL', '备份策略调整', '调整月度备份保留周期。', 'OPEN', '2026-11-20 18:00:00', NULL, '2026-11-05 09:30:00'),
    (105, 'TK-DEMO-0105', 2, 4, 5, 'IOT', 'HIGH', '设备告警延迟', '物联网告警消息延迟。', 'IN_PROGRESS', '2026-11-15 18:00:00', NULL, '2026-11-06 13:00:00'),
    (106, 'TK-DEMO-0106', 1, 3, 5, 'NETWORK', 'URGENT', '跨区访问失败', '跨区域访问间歇性失败。', 'RESOLVED', '2026-11-10 18:00:00', '2026-11-11 10:00:00', '2026-11-07 08:40:00'),
    (107, 'TK-DEMO-0107', 2, 4, 5, 'ACCOUNT', 'NORMAL', '权限组同步', '权限组同步未完成。', 'CLOSED', '2026-11-12 18:00:00', '2026-11-12 15:00:00', '2026-11-08 09:20:00'),
    (108, 'TK-DEMO-0108', 1, 3, 5, 'CLOUD', 'HIGH', '容器启动超时', '新版本容器启动时间过长。', 'OPEN', '2026-11-14 18:00:00', NULL, '2026-11-09 15:00:00'),
    (109, 'TK-DEMO-0109', 2, 4, 5, 'IOT', 'NORMAL', '设备数据缺失', '部分设备未上报数据。', 'IN_PROGRESS', '2026-11-17 18:00:00', NULL, '2026-11-10 10:15:00'),
    (110, 'TK-DEMO-0110', 1, 3, 5, 'NETWORK', 'LOW', 'DNS 解析咨询', '咨询内部域名解析配置。', 'CLOSED', '2026-11-13 18:00:00', '2026-11-13 11:00:00', '2026-11-11 09:00:00'),
    (111, 'TK-DEMO-0111', 2, 4, 5, 'ACCOUNT', 'URGENT', '管理员锁定', '企业管理员账号被锁定。', 'RESOLVED', '2026-11-16 18:00:00', '2026-11-17 09:00:00', '2026-11-12 14:00:00'),
    (112, 'TK-DEMO-0112', 1, 3, 5, 'CLOUD', 'NORMAL', '磁盘空间告警', '云主机磁盘空间不足。', 'OPEN', '2026-11-21 18:00:00', NULL, '2026-11-13 11:30:00'),
    (113, 'TK-DEMO-0113', 2, 4, 5, 'IOT', 'HIGH', '车队位置漂移', '车辆位置数据出现漂移。', 'IN_PROGRESS', '2026-11-18 18:00:00', NULL, '2026-11-14 12:00:00'),
    (114, 'TK-DEMO-0114', 1, 3, 5, 'NETWORK', 'NORMAL', 'VPN 连接问题', '办公 VPN 无法连接。', 'CLOSED', '2026-11-16 18:00:00', '2026-11-16 17:00:00', '2026-11-15 08:50:00'),
    (115, 'TK-DEMO-0115', 2, 4, 5, 'ACCOUNT', 'LOW', '联系人信息更新', '更新企业联系人信息。', 'OPEN', '2026-11-22 18:00:00', NULL, '2026-11-16 10:30:00'),
    (116, 'TK-DEMO-0116', 1, 3, 5, 'CLOUD', 'URGENT', '数据库连接异常', '应用连接数据库失败。', 'IN_PROGRESS', '2026-11-19 18:00:00', NULL, '2026-11-17 13:40:00'),
    (117, 'TK-DEMO-0117', 2, 4, 5, 'IOT', 'NORMAL', '传感器校准', '传感器需要重新校准。', 'RESOLVED', '2026-11-19 18:00:00', '2026-11-20 09:00:00', '2026-11-18 09:10:00'),
    (118, 'TK-DEMO-0118', 1, 3, 5, 'NETWORK', 'HIGH', '出口带宽调整', '申请临时提升出口带宽。', 'OPEN', '2026-11-23 18:00:00', NULL, '2026-11-18 15:10:00'),
    (119, 'TK-DEMO-0119', 2, 4, 5, 'ACCOUNT', 'NORMAL', '单点登录配置', '配置企业单点登录参数。', 'IN_PROGRESS', '2026-11-24 18:00:00', NULL, '2026-11-19 09:00:00'),
    (120, 'TK-DEMO-0120', 1, 3, 5, 'CLOUD', 'LOW', '日志导出咨询', '咨询审计日志导出方式。', 'CLOSED', '2026-11-20 18:00:00', '2026-11-20 11:00:00', '2026-11-19 11:30:00'),
    (121, 'TK-DEMO-0121', 2, 4, 5, 'IOT', 'HIGH', '网关心跳异常', '边缘网关心跳间歇性丢失。', 'OPEN', '2026-11-25 18:00:00', NULL, '2026-11-20 10:00:00'),
    (122, 'TK-DEMO-0122', 1, 3, 5, 'NETWORK', 'NORMAL', '路由策略咨询', '咨询跨区路由策略。', 'OPEN', '2026-11-26 18:00:00', NULL, '2026-11-20 11:00:00');

-- 政企客户服务与营销运营平台的业务表。
--
-- 阅读这份文件时，可以把它理解成业务对象之间的“关系地图”：
-- 1. enterprise_customer 是企业客户主表；
-- 2. user_account 和 user_role 描述登录人员及其职责；
-- 3. product_package、marketing_campaign、sales_order 描述销售链路；
-- 4. service_contract、service_ticket 描述成交后的交付和服务链路；
-- 5. ticket_satisfaction 保存服务完成后的客户反馈。
--
-- 网关表仍由 schema.sql 管理，业务表与网关表分开，便于独立演进。
-- 所有 *_id 字段都是外键关系的入口，避免订单、合同、工单指向不存在的业务对象。

-- 企业客户是多租户权限的基础：同一个企业下的用户只能访问本企业允许的数据。
CREATE TABLE IF NOT EXISTS enterprise_customer (
    id BIGINT PRIMARY KEY AUTO_INCREMENT, -- 企业内部主键，也是其他业务表的 enterprise_id 来源
    enterprise_name VARCHAR(200) NOT NULL, -- 企业展示名称
    credit_code VARCHAR(32) NOT NULL, -- 统一社会信用代码；演示环境使用虚构值
    industry VARCHAR(100) NOT NULL, -- 行业，用于客户分群和运营指标统计
    region VARCHAR(100) NOT NULL, -- 所属区域，用于区域运营和数据权限
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', -- ACTIVE/INACTIVE
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, -- 首次进入平台的时间
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, -- 最近一次资料变更时间
    UNIQUE KEY uk_enterprise_credit_code (credit_code),
    KEY idx_enterprise_region_status_id (region, status, id)
);

-- 平台登录账户。enterprise_id 为空表示平台侧人员，例如运营管理员或客服；
-- enterprise_id 有值表示企业客户侧人员。
CREATE TABLE IF NOT EXISTS user_account (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    enterprise_id BIGINT NULL, -- NULL=平台人员；非 NULL=属于某个企业客户
    username VARCHAR(100) NOT NULL, -- 登录名，不能重复
    display_name VARCHAR(100) NOT NULL, -- 页面显示名称
    password_hash VARCHAR(255) NOT NULL, -- 只保存密码摘要，不保存明文密码
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', -- ACTIVE/LOCKED/DISABLED
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_username (username),
    KEY idx_user_enterprise (enterprise_id),
    CONSTRAINT fk_user_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id)
);

-- 用户角色采用多对多关系：一个人可以同时拥有多个职责，一个角色也可以分配给多人。
-- 角色示例：OPS_ADMIN、CUSTOMER_MANAGER、ENTERPRISE_ADMIN、SERVICE_AGENT。
CREATE TABLE IF NOT EXISTS user_role (
    user_id BIGINT NOT NULL,
    role_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (user_id, role_code),
    CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES user_account (id)
);

-- 客户经理和企业客户的分配关系。
-- 它既用于工作台展示，也用于限制客户经理只能查询自己负责的企业。
CREATE TABLE IF NOT EXISTS customer_manager_assignment (
    enterprise_id BIGINT NOT NULL,
    manager_id BIGINT NOT NULL,
    assigned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (enterprise_id, manager_id),
    CONSTRAINT fk_assignment_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    CONSTRAINT fk_assignment_manager FOREIGN KEY (manager_id) REFERENCES user_account (id)
);

-- 可销售的运营商产品或套餐。
-- 订单只引用这里的 product_id，不直接把产品名称和价格写死在订单接口中。
CREATE TABLE IF NOT EXISTS product_package (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    product_code VARCHAR(64) NOT NULL,
    product_name VARCHAR(200) NOT NULL,
    description VARCHAR(1000) NOT NULL,
    billing_cycle VARCHAR(32) NOT NULL, -- MONTHLY/YEARLY 等计费周期
    monthly_price DECIMAL(12, 2) NOT NULL, -- 演示价格；真实计费系统不在本项目范围
    target_customer_type VARCHAR(64) NOT NULL DEFAULT 'ENTERPRISE', -- 产品适用的客户类型
    status VARCHAR(32) NOT NULL DEFAULT 'ON_SALE', -- DRAFT/ON_SALE/OFF_SALE
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_product_code (product_code),
    KEY idx_product_status_id (status, id)
);

-- 营销活动定义。活动可以被订单引用，从而追踪优惠来源和转化效果。
CREATE TABLE IF NOT EXISTS marketing_campaign (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    campaign_name VARCHAR(200) NOT NULL,
    campaign_type VARCHAR(64) NOT NULL, -- DISCOUNT/COUPON/REFERRAL 等活动类型
    discount_rate DECIMAL(5, 2) NULL, -- 例如 0.90 表示按原价九折
    start_at DATETIME NOT NULL, -- 活动开始时间
    end_at DATETIME NOT NULL, -- 活动结束时间
    status VARCHAR(32) NOT NULL DEFAULT 'DRAFT', -- DRAFT/ACTIVE/ENDED
    created_by BIGINT NOT NULL, -- 创建活动的运营人员
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_campaign_creator FOREIGN KEY (created_by) REFERENCES user_account (id),
    KEY idx_campaign_status_time (status, start_at, end_at)
);

-- 销售线索记录客户经理的前期跟进过程。
-- 它与订单分开：线索可能最终没有成交，不能直接当成订单。
CREATE TABLE IF NOT EXISTS sales_lead (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    enterprise_id BIGINT NOT NULL,
    manager_id BIGINT NOT NULL,
    source VARCHAR(64) NOT NULL,
    contact_name VARCHAR(100) NOT NULL,
    contact_phone VARCHAR(32) NOT NULL,
    stage VARCHAR(32) NOT NULL DEFAULT 'NEW', -- NEW/QUALIFIED/PROPOSAL/WON/LOST
    next_follow_up_at DATETIME NULL, -- 客户经理下一次跟进时间
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_lead_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    CONSTRAINT fk_lead_manager FOREIGN KEY (manager_id) REFERENCES user_account (id),
    KEY idx_lead_manager_stage (manager_id, stage)
);

-- 销售订单表示一次产品订购意向或成交记录。
-- status 是订单状态机的当前状态，后续业务服务应只允许合法的状态流转。
CREATE TABLE IF NOT EXISTS sales_order (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    order_no VARCHAR(64) NOT NULL,
    enterprise_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    manager_id BIGINT NOT NULL,
    campaign_id BIGINT NULL,
    quantity INT NOT NULL, -- 订购数量
    total_amount DECIMAL(12, 2) NOT NULL, -- 当前订单金额快照，避免产品价格变化影响历史订单
    version INT NOT NULL DEFAULT 0, -- 乐观锁版本号，状态变更走 CAS 防止并发覆盖
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING_APPROVAL', -- PENDING_APPROVAL/APPROVED/REJECTED/CANCELLED
    ordered_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, -- 下单时间
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, -- 状态变更时间
    UNIQUE KEY uk_order_no (order_no),
    CONSTRAINT fk_order_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    CONSTRAINT fk_order_product FOREIGN KEY (product_id) REFERENCES product_package (id),
    CONSTRAINT fk_order_manager FOREIGN KEY (manager_id) REFERENCES user_account (id),
    CONSTRAINT fk_order_campaign FOREIGN KEY (campaign_id) REFERENCES marketing_campaign (id),
    KEY idx_order_enterprise_status_time (enterprise_id, status, ordered_at),
    KEY idx_order_manager_created (manager_id, ordered_at),
    -- 游标分页覆盖索引：按主键推进时无需回表取 status / ordered_at。
    KEY idx_order_cursor_cover (id, enterprise_id, status, ordered_at)
);

-- 合同是订单审批后的履约依据。
-- 一个合同关联一个订单和一个企业，保存合同期限、金额和当前状态。
CREATE TABLE IF NOT EXISTS service_contract (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contract_no VARCHAR(64) NOT NULL,
    order_id BIGINT NOT NULL,
    enterprise_id BIGINT NOT NULL,
    start_date DATE NOT NULL, -- 合同生效日
    end_date DATE NOT NULL, -- 合同到期日，用于到期提醒指标
    amount DECIMAL(12, 2) NOT NULL, -- 合同金额快照
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', -- DRAFT/ACTIVE/EXPIRED/TERMINATED
    UNIQUE KEY uk_contract_no (contract_no),
    CONSTRAINT fk_contract_order FOREIGN KEY (order_id) REFERENCES sales_order (id),
    CONSTRAINT fk_contract_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    KEY idx_contract_expiry (status, end_date)
);

-- 服务工单表示合同或产品交付后的服务请求。
-- 工单既用于客服工作台，也用于 SLA 和满意度指标。
CREATE TABLE IF NOT EXISTS service_ticket (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_no VARCHAR(64) NOT NULL,
    enterprise_id BIGINT NOT NULL,
    contract_id BIGINT NULL, -- 客户基于哪份合同报障；NULL=历史工单或非合同类服务请求
    created_by BIGINT NOT NULL,
    assignee_id BIGINT NULL,
    category VARCHAR(64) NOT NULL, -- CLOUD/IOT/NETWORK/ACCOUNT 等问题类别
    priority VARCHAR(32) NOT NULL DEFAULT 'NORMAL', -- LOW/NORMAL/HIGH/URGENT
    title VARCHAR(200) NOT NULL, -- 工单摘要
    description VARCHAR(2000) NOT NULL, -- 问题详细描述
    status VARCHAR(32) NOT NULL DEFAULT 'OPEN', -- OPEN/IN_PROGRESS/RESOLVED/CLOSED
    version INT NOT NULL DEFAULT 0, -- 乐观锁版本号，状态流转走 CAS 防止并发覆盖
    sla_deadline DATETIME NOT NULL, -- 必须完成处理的时间点
    resolved_at DATETIME NULL, -- 实际解决时间，用于计算 SLA 是否达标
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ticket_no (ticket_no),
    CONSTRAINT fk_ticket_enterprise FOREIGN KEY (enterprise_id) REFERENCES enterprise_customer (id),
    CONSTRAINT fk_ticket_contract FOREIGN KEY (contract_id) REFERENCES service_contract (id),
    CONSTRAINT fk_ticket_creator FOREIGN KEY (created_by) REFERENCES user_account (id),
    CONSTRAINT fk_ticket_assignee FOREIGN KEY (assignee_id) REFERENCES user_account (id),
    KEY idx_ticket_assignee_status_time (assignee_id, status, created_at),
    KEY idx_ticket_sla (status, sla_deadline),
    KEY idx_ticket_contract (contract_id)
);

-- 每个已完成工单最多一条满意度评价。
-- score 使用 1~5 分，后续可以由应用层做范围校验。
CREATE TABLE IF NOT EXISTS ticket_satisfaction (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    score TINYINT NOT NULL,
    comment VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_satisfaction_ticket FOREIGN KEY (ticket_id) REFERENCES service_ticket (id),
    UNIQUE KEY uk_satisfaction_ticket (ticket_id)
);

-- 工单创建幂等：同一操作者 + 同一 Idempotency-Key 只对应一张工单。
-- 幂等记录与工单在同一事务中写入，唯一键负责并发抢占。
CREATE TABLE IF NOT EXISTS ticket_idempotency (
    actor_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    ticket_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_id, idempotency_key),
    KEY idx_ticket_idempotency_ticket (ticket_id)
);

-- 派生分析数据集：由项目二的合成指标数据迁入，供 Agent 指标查询与报告趋势使用。
-- enterprise_id=0 表示平台级聚合数据，仅平台角色可见；企业数据按区域归属 1/2。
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

-- 对外查询视图：维度名与项目二 metric_catalog 保持一致。
CREATE OR REPLACE VIEW agent_metric_daily_dim AS
SELECT id, enterprise_id, metric_id, stat_date, region, industry, category,
       product_code AS product, campaign_id AS campaign, priority, assignee_id, value,
       anomaly_case_id
FROM agent_metric_daily;

-- 运行态异常事件（不含评测标注）；项目二 full 模式从项目一读取。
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

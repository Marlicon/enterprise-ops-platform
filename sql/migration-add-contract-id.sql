-- 幂等迁移：为已有 business_db 的 service_ticket 表增加 contract_id 列。
-- 新初始化的库由 business-schema.sql 直接建含该列的表，无需执行本脚本。
-- 已有数据卷需手工执行一次：
--   docker exec -i enterprise-ops-platform-mysql-business mysql -uroot -p<ROOT_PW> business_db < sql/migration-add-contract-id.sql

SET @column_exists = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'service_ticket'
      AND COLUMN_NAME = 'contract_id'
);

SET @add_column = IF(@column_exists = 0,
    'ALTER TABLE service_ticket ADD COLUMN contract_id BIGINT NULL AFTER enterprise_id',
    'SELECT ''service_ticket.contract_id already exists; skipped'' AS migration_status');
PREPARE statement FROM @add_column;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @fk_exists = (
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'service_ticket'
      AND CONSTRAINT_NAME = 'fk_ticket_contract'
);

SET @add_fk = IF(@fk_exists = 0,
    'ALTER TABLE service_ticket ADD CONSTRAINT fk_ticket_contract FOREIGN KEY (contract_id) REFERENCES service_contract (id), ADD KEY idx_ticket_contract (contract_id)',
    'SELECT ''fk_ticket_contract already exists; skipped'' AS migration_status');
PREPARE statement FROM @add_fk;
EXECUTE statement;
DEALLOCATE PREPARE statement;

-- 业务库账号与授权（微服务部署）。
-- 网关服务用只读账号访问业务库执行指标 SQL，业务服务用读写账号。
-- 密码是演示值，可用 BUSINESS_DB_PASSWORD 环境变量对齐 docker-compose。
CREATE USER IF NOT EXISTS 'business_readonly'@'%' IDENTIFIED BY 'change-me-readonly';
GRANT SELECT ON business_db.* TO 'business_readonly'@'%';
GRANT SELECT, INSERT, UPDATE ON business_db.* TO 'enterprise_ops_app'@'%';
FLUSH PRIVILEGES;

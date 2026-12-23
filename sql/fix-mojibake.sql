-- 修复初始化导入时因 MySQL 客户端默认 latin1 造成的 UTF-8 双重编码。
-- 现象：界面显示「云主机访问异常」为「äº‘ä¸»æœºè®¿é—®å¼‚å¸¸」。
-- 用法：mysql --default-character-set=utf8mb4 -u<user> -p <database> < sql/fix-mojibake.sql
-- 原理：把 utf8mb4 列中的 mojibake 字符串按 latin1(MySQL 实际为 cp1252) 转回原始字节，再按 utf8mb4 解读。
-- 条件：仅处理包含 Latin-1/cp1252 特征字符的列，已正确的中文不受影响。

SET NAMES utf8mb4;
START TRANSACTION;

UPDATE `enterprise_customer` SET `enterprise_name` = CONVERT(CAST(CONVERT(`enterprise_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `enterprise_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `enterprise_customer` SET `credit_code` = CONVERT(CAST(CONVERT(`credit_code` USING latin1) AS BINARY) USING utf8mb4) WHERE `credit_code` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `enterprise_customer` SET `industry` = CONVERT(CAST(CONVERT(`industry` USING latin1) AS BINARY) USING utf8mb4) WHERE `industry` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `enterprise_customer` SET `region` = CONVERT(CAST(CONVERT(`region` USING latin1) AS BINARY) USING utf8mb4) WHERE `region` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `enterprise_customer` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `marketing_campaign` SET `campaign_name` = CONVERT(CAST(CONVERT(`campaign_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `campaign_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `marketing_campaign` SET `campaign_type` = CONVERT(CAST(CONVERT(`campaign_type` USING latin1) AS BINARY) USING utf8mb4) WHERE `campaign_type` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `marketing_campaign` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `metric_definition` SET `domain` = CONVERT(CAST(CONVERT(`domain` USING latin1) AS BINARY) USING utf8mb4) WHERE `domain` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `metric_name` = CONVERT(CAST(CONVERT(`metric_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `metric_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `business_definition` = CONVERT(CAST(CONVERT(`business_definition` USING latin1) AS BINARY) USING utf8mb4) WHERE `business_definition` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `grain` = CONVERT(CAST(CONVERT(`grain` USING latin1) AS BINARY) USING utf8mb4) WHERE `grain` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `time_dimension` = CONVERT(CAST(CONVERT(`time_dimension` USING latin1) AS BINARY) USING utf8mb4) WHERE `time_dimension` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `sql_template` = CONVERT(CAST(CONVERT(`sql_template` USING latin1) AS BINARY) USING utf8mb4) WHERE `sql_template` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `owner` = CONVERT(CAST(CONVERT(`owner` USING latin1) AS BINARY) USING utf8mb4) WHERE `owner` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_definition` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `metric_snapshot` SET `id` = CONVERT(CAST(CONVERT(`id` USING latin1) AS BINARY) USING utf8mb4) WHERE `id` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `metric_snapshot` SET `data_checksum` = CONVERT(CAST(CONVERT(`data_checksum` USING latin1) AS BINARY) USING utf8mb4) WHERE `data_checksum` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `product_package` SET `product_code` = CONVERT(CAST(CONVERT(`product_code` USING latin1) AS BINARY) USING utf8mb4) WHERE `product_code` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `product_package` SET `product_name` = CONVERT(CAST(CONVERT(`product_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `product_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `product_package` SET `description` = CONVERT(CAST(CONVERT(`description` USING latin1) AS BINARY) USING utf8mb4) WHERE `description` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `product_package` SET `billing_cycle` = CONVERT(CAST(CONVERT(`billing_cycle` USING latin1) AS BINARY) USING utf8mb4) WHERE `billing_cycle` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `product_package` SET `target_customer_type` = CONVERT(CAST(CONVERT(`target_customer_type` USING latin1) AS BINARY) USING utf8mb4) WHERE `target_customer_type` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `product_package` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `query_audit` SET `request_id` = CONVERT(CAST(CONVERT(`request_id` USING latin1) AS BINARY) USING utf8mb4) WHERE `request_id` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `tenant_id` = CONVERT(CAST(CONVERT(`tenant_id` USING latin1) AS BINARY) USING utf8mb4) WHERE `tenant_id` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `caller` = CONVERT(CAST(CONVERT(`caller` USING latin1) AS BINARY) USING utf8mb4) WHERE `caller` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `sql_executed` = CONVERT(CAST(CONVERT(`sql_executed` USING latin1) AS BINARY) USING utf8mb4) WHERE `sql_executed` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `candidate_sql` = CONVERT(CAST(CONVERT(`candidate_sql` USING latin1) AS BINARY) USING utf8mb4) WHERE `candidate_sql` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `verdict` = CONVERT(CAST(CONVERT(`verdict` USING latin1) AS BINARY) USING utf8mb4) WHERE `verdict` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `blocked_reason` = CONVERT(CAST(CONVERT(`blocked_reason` USING latin1) AS BINARY) USING utf8mb4) WHERE `blocked_reason` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `query_audit` SET `snapshot_id` = CONVERT(CAST(CONVERT(`snapshot_id` USING latin1) AS BINARY) USING utf8mb4) WHERE `snapshot_id` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `sales_lead` SET `source` = CONVERT(CAST(CONVERT(`source` USING latin1) AS BINARY) USING utf8mb4) WHERE `source` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `sales_lead` SET `contact_name` = CONVERT(CAST(CONVERT(`contact_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `contact_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `sales_lead` SET `contact_phone` = CONVERT(CAST(CONVERT(`contact_phone` USING latin1) AS BINARY) USING utf8mb4) WHERE `contact_phone` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `sales_lead` SET `stage` = CONVERT(CAST(CONVERT(`stage` USING latin1) AS BINARY) USING utf8mb4) WHERE `stage` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `sales_order` SET `order_no` = CONVERT(CAST(CONVERT(`order_no` USING latin1) AS BINARY) USING utf8mb4) WHERE `order_no` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `sales_order` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `service_contract` SET `contract_no` = CONVERT(CAST(CONVERT(`contract_no` USING latin1) AS BINARY) USING utf8mb4) WHERE `contract_no` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_contract` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `service_ticket` SET `ticket_no` = CONVERT(CAST(CONVERT(`ticket_no` USING latin1) AS BINARY) USING utf8mb4) WHERE `ticket_no` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_ticket` SET `category` = CONVERT(CAST(CONVERT(`category` USING latin1) AS BINARY) USING utf8mb4) WHERE `category` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_ticket` SET `priority` = CONVERT(CAST(CONVERT(`priority` USING latin1) AS BINARY) USING utf8mb4) WHERE `priority` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_ticket` SET `title` = CONVERT(CAST(CONVERT(`title` USING latin1) AS BINARY) USING utf8mb4) WHERE `title` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_ticket` SET `description` = CONVERT(CAST(CONVERT(`description` USING latin1) AS BINARY) USING utf8mb4) WHERE `description` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `service_ticket` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `ticket_satisfaction` SET `comment` = CONVERT(CAST(CONVERT(`comment` USING latin1) AS BINARY) USING utf8mb4) WHERE `comment` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `user_account` SET `username` = CONVERT(CAST(CONVERT(`username` USING latin1) AS BINARY) USING utf8mb4) WHERE `username` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `user_account` SET `display_name` = CONVERT(CAST(CONVERT(`display_name` USING latin1) AS BINARY) USING utf8mb4) WHERE `display_name` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `user_account` SET `password_hash` = CONVERT(CAST(CONVERT(`password_hash` USING latin1) AS BINARY) USING utf8mb4) WHERE `password_hash` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';
UPDATE `user_account` SET `status` = CONVERT(CAST(CONVERT(`status` USING latin1) AS BINARY) USING utf8mb4) WHERE `status` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

UPDATE `user_role` SET `role_code` = CONVERT(CAST(CONVERT(`role_code` USING latin1) AS BINARY) USING utf8mb4) WHERE `role_code` REGEXP '[À-ÿ‘’“”†‡…–—˜€]';

COMMIT;

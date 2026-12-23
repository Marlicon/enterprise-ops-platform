-- v4 单服务：给受控查询的只读账号补 SHOW VIEW 权限。
--
-- 背景：业务只读账号 business_readonly 只有 SELECT ON business_db.*。MySQL 8.4 下
-- EXPLAIN FORMAT=JSON 作用在视图 agent_metric_daily_dim 上时，除 SELECT 外还需要
-- SHOW VIEW 权限，否则 QueryCostGate 的成本闸门会直接抛 error 1345：
--   "EXPLAIN/SHOW can not be issued; lacking privileges for underlying table"
-- （旧双容器 compose 只跑 business-grants.sql，从空卷初始化时会复现；本文件补齐授权，
--  仍不改变 sql/ 目录的内容。）
-- 该授权只增加“看视图定义/解释计划”的能力，不增加任何写权限。
GRANT SHOW VIEW ON business_db.* TO 'business_readonly'@'%';
FLUSH PRIVILEGES;

-- 已有数据卷升级：为订单游标分页补覆盖索引（新初始化的库已包含）。
-- MySQL 8.4 不支持 ADD INDEX IF NOT EXISTS，用 information_schema 判定后动态执行。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_order_cursor_index;
DELIMITER $$
CREATE PROCEDURE add_order_cursor_index()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE()
          AND table_name = 'sales_order'
          AND index_name = 'idx_order_cursor_cover'
    ) THEN
        ALTER TABLE sales_order
            ADD INDEX idx_order_cursor_cover (id, enterprise_id, status, ordered_at);
    END IF;
END$$
DELIMITER ;

CALL add_order_cursor_index();
DROP PROCEDURE IF EXISTS add_order_cursor_index;

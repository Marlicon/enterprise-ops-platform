package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * satisfied 子查询必须限定外层表名。若写成 WHERE s.ticket_id = id，
 * MySQL 会把 id 解析成内层 ticket_satisfaction 的主键，导致所有工单都显示已评价。
 */
class ServiceTicketMapperSqlTest {

    @Test
    void satisfiedExistsSubqueryQualifiesOuterTable() {
        Method[] methods = ServiceTicketMapper.class.getDeclaredMethods();
        int checked = 0;
        for (Method method : methods) {
            Select select = method.getAnnotation(Select.class);
            if (select == null) continue;
            String sql = String.join(" ", select.value());
            if (!sql.contains("AS satisfied")) continue;
            assertTrue(sql.contains("s.ticket_id = service_ticket.id"),
                    method.getName() + " 的 satisfied 子查询未限定外层表名，会误判已评价状态");
            assertTrue(sql.contains("AS satisfaction_score"),
                    method.getName() + " 的工单查询未返回满意度分值");
            checked++;
        }
        assertTrue(checked >= 2, "列表与详情查询都应返回 satisfied 与 satisfaction_score");
    }
}

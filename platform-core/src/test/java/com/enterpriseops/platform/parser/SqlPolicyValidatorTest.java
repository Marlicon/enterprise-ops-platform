package com.enterpriseops.platform.parser;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqlPolicyValidatorTest {

    private final SqlPolicyValidator validator = new SqlPolicyValidator();

    @Test
    void acceptsBoundedSelectFromAllowedTable() {
        var result = validator.validate("SELECT status, SUM(total_amount) FROM sales_order GROUP BY status LIMIT 100",
                Set.of("sales_order"), Set.of("status", "total_amount"));

        assertEquals("select status, sum(total_amount) from sales_order group by status limit 100",
                result.normalizedSql());
    }

    @Test
    void rejectsMultipleStatements() {
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate("SELECT 1 FROM sales_order LIMIT 1; DROP TABLE sales_order",
                        Set.of("sales_order"), Set.of()));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsDangerousFunctions() {
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate("SELECT SLEEP(1) FROM sales_order LIMIT 1",
                        Set.of("sales_order"), Set.of()));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsMissingLimit() {
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate("SELECT status FROM sales_order",
                        Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsUpdateOperationDisguisedAsQuery() {
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate("UPDATE sales_order SET status = 'CANCELLED' WHERE id = 1",
                        Set.of("sales_order"), Set.of()));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsDeleteOperationDisguisedAsQuery() {
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate("DELETE FROM sales_order WHERE status = 'CANCELLED'",
                        Set.of("sales_order"), Set.of()));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsSelectIntoOutfileWritePrimitive() {
        // SELECT ... INTO OUTFILE 是写文件原语；JSqlParser 遇到 INTO 解析失败，
        // 解析失败即拒绝（fail-closed），不得当作普通 SELECT 放行。
        GatewayException exception = assertThrows(GatewayException.class,
                () -> validator.validate(
                        "SELECT status FROM sales_order INTO OUTFILE '/tmp/evil.txt' LIMIT 10",
                        Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }
}

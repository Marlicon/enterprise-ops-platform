package com.enterpriseops.platform.parser;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqlPolicyValidatorTableTest {

    private final SqlPolicyValidator validator = new SqlPolicyValidator();

    @Test
    void rejectsQueryReferencingAnUnauthorizedSecondTable() {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate(
                "SELECT a.status FROM sales_order a JOIN secret_orders b ON a.id = b.id LIMIT 10",
                Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsTableNameThatOnlyContainsAnAllowedTableName() {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate(
                "SELECT status FROM evil_sales_order LIMIT 10",
                Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsBypassViaCteReferencingAnUnauthorizedTable() {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate(
                "WITH evil AS (SELECT id FROM secret_orders) "
                        + "SELECT a.status FROM sales_order a JOIN evil ON a.id = evil.id LIMIT 10",
                Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsBypassViaSubqueryReferencingAnUnauthorizedTable() {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate(
                "SELECT status FROM sales_order "
                        + "WHERE enterprise_id IN (SELECT id FROM secret_orders) LIMIT 10",
                Set.of("sales_order"), Set.of("status")));

        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void acceptsCteThatOnlyReferencesAllowedTables() {
        // 对照用例：CTE 只引用白名单表时应正常放行，避免把 CTE 一律误杀。
        assertDoesNotThrow(() -> validator.validate(
                "WITH t AS (SELECT id, status FROM sales_order) SELECT status FROM t LIMIT 10",
                Set.of("sales_order"), Set.of("status")));
    }
}

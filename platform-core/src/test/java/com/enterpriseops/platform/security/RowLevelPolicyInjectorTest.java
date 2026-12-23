package com.enterpriseops.platform.security;

import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RowLevelPolicyInjectorTest {

    private final RowLevelPolicyInjector injector = new RowLevelPolicyInjector();

    @Test
    void injectsTenantPredicateBeforeGroupBy() {
        String result = injector.inject(
                "SELECT status, COUNT(*) FROM sales_order GROUP BY status LIMIT 100",
                "enterprise_id",
                new TenantContext("1", "ENTERPRISE_ADMIN"));

        assertTrue(result.matches("(?is).*where\\s+enterprise_id\\s*=\\s*'1'.*group by.*"));
    }

    @Test
    void rejectsMissingTenantContext() {
        assertThrows(GatewayException.class, () -> injector.inject(
                "SELECT status FROM sales_order LIMIT 10",
                "enterprise_id",
                null));
    }

    @Test
    void escapesTenantLiteral() {
        String result = injector.inject(
                "SELECT status FROM sales_order LIMIT 10",
                "enterprise_id",
                new TenantContext("1'unsafe", "ENTERPRISE_ADMIN"));

        assertTrue(result.contains("'1''unsafe'"));
    }

    @Test
    void neutralizesSqlInjectionPayloadInTenantLiteral() {
        String result = injector.inject(
                "SELECT status FROM sales_order LIMIT 10",
                "enterprise_id",
                new TenantContext("1' OR '1'='1", "ENTERPRISE_ADMIN"));

        // 转义后整段成为单一字符串字面量，引号被双写，无法闭合出裸的 OR 恒真条件。
        assertTrue(result.contains("enterprise_id = '1'' OR ''1''=''1'"));
        // 防御性断言：结果中不该出现可被执行的"enterprise_id = '1' OR ..."形态。
        assertTrue(!result.matches("(?is).*enterprise_id\\s*=\\s*'1'\\s+OR\\s+.*"));
    }

    @Test
    void platformAdminDoesNotReceiveMagicTenantPredicate() {
        String result = injector.inject(
                "SELECT enterprise_id, COUNT(*) FROM sales_order GROUP BY enterprise_id",
                "enterprise_id",
                new TenantContext(null, "OPS_ADMIN", "1"));

        assertTrue(result.matches("(?is).*select.*from sales_order.*group by.*"));
        assertTrue(!result.contains("'platform'"));
    }

    @Test
    void customerManagerReceivesAssignmentPredicate() {
        String result = injector.inject(
                "SELECT enterprise_id, COUNT(*) FROM sales_order GROUP BY enterprise_id",
                "enterprise_id",
                new TenantContext(null, "CUSTOMER_MANAGER", "2"));

        assertTrue(result.contains("customer_manager_assignment"));
        assertTrue(result.contains("manager_id = 2"));
    }
}

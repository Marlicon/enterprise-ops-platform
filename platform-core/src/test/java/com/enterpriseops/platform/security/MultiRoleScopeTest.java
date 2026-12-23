package com.enterpriseops.platform.security;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 多角色用户：动作权限取并集，数据作用域取最严格，不得用主角色放大可见范围。 */
class MultiRoleScopeTest {

    private final RowLevelPolicyInjector injector = new RowLevelPolicyInjector();

    private static final String SQL =
            "SELECT status, COUNT(*) FROM sales_order GROUP BY status";

    @Test
    void adminPlusEnterpriseAdminUsesEnterpriseScopeNotAdmin() {
        // role=主角色 OPS_ADMIN，但完整 roles 含 ENTERPRISE_ADMIN → 作用域必须收窄到企业。
        TenantContext context = new TenantContext("42", "OPS_ADMIN", "7",
                List.of("OPS_ADMIN", "ENTERPRISE_ADMIN"));

        String result = injector.inject(SQL, "enterprise_id", context);

        assertTrue(result.matches("(?is).*where\\s+enterprise_id\\s*=\\s*'42'.*"),
                "多角色应取最严格作用域，不得因主角色是管理员而全局放行: " + result);
    }

    @Test
    void adminPlusCustomerManagerUsesAssignmentScope() {
        TenantContext context = new TenantContext("platform", "OPS_ADMIN", "9",
                List.of("OPS_ADMIN", "CUSTOMER_MANAGER"));

        String result = injector.inject(SQL, "enterprise_id", context);

        assertTrue(result.contains(ASSIGNMENT_HINT), "客户经理作用域应注入分配表子查询: " + result);
        assertTrue(result.contains("manager_id = 9"));
        assertFalse(result.contains("enterprise_id = 'platform'"));
    }

    private static final String ASSIGNMENT_HINT = "customer_manager_assignment";

    @Test
    void twoEnterpriseRolesStayEnterpriseScoped() {
        TenantContext context = new TenantContext("7", "ENTERPRISE_USER", "3",
                List.of("ENTERPRISE_ADMIN", "ENTERPRISE_USER"));

        String result = injector.inject(SQL, "enterprise_id", context);

        assertTrue(result.matches("(?is).*where\\s+enterprise_id\\s*=\\s*'7'.*"));
    }

    @Test
    void unregisteredRoleIsTreatedAsMostRestrictiveScope() {
        // 未登记角色在 scopeRole 中取最严格（strictness=3），落入企业分支；
        // 无 tenantId 时显式拒绝，而不是静默放行。
        TenantContext context = new TenantContext(null, "UNKNOWN_ROLE", "5",
                List.of("OPS_ADMIN", "UNKNOWN_ROLE"));

        GatewayException exception = assertThrows(GatewayException.class,
                () -> injector.inject(SQL, "enterprise_id", context));

        assertEquals(ErrorCode.AUTHENTICATION_FAILED, exception.errorCode());
    }

    @Test
    void rejectsUnionStatementWithDedicatedErrorCode() {
        TenantContext context = new TenantContext("1", "ENTERPRISE_ADMIN");
        String unionSql = "SELECT status FROM sales_order UNION SELECT status FROM service_ticket";

        GatewayException exception = assertThrows(GatewayException.class,
                () -> injector.inject(unionSql, "enterprise_id", context));

        assertEquals(ErrorCode.ROW_POLICY_UNSUPPORTED, exception.errorCode());
    }

    @Test
    void rejectsSetOperationWithDedicatedErrorCode() {
        TenantContext context = new TenantContext("1", "ENTERPRISE_ADMIN");
        String unionSql = "SELECT status FROM sales_order EXCEPT SELECT status FROM service_ticket";

        GatewayException exception = assertThrows(GatewayException.class,
                () -> injector.inject(unionSql, "enterprise_id", context));

        assertEquals(ErrorCode.ROW_POLICY_UNSUPPORTED, exception.errorCode());
    }

    @Test
    void platformAdminWithSingleRoleRemainsGlobal() {
        // 回归：单角色管理员仍应全局可见，避免最严格作用域逻辑误伤合法管理员。
        String result = injector.inject(SQL, "enterprise_id",
                new TenantContext("platform", "OPS_ADMIN", "1"));

        assertFalse(result.matches("(?is).*where\\s+enterprise_id\\s*=.*"));
    }
}

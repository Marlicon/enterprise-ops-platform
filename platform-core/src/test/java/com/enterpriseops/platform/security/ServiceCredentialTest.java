package com.enterpriseops.platform.security;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 服务级凭证：与 human 共用 RBAC 机制，但审计 caller 可区分主体，且不持有任何写权限点。 */
class ServiceCredentialTest {

    @Test
    void auditCallerSeparatesHumanAndService() {
        TenantContext human = new TenantContext("1", "ENTERPRISE_ADMIN", "3",
                List.of("ENTERPRISE_ADMIN"), "human");
        TenantContext service = new TenantContext("1", "SERVICE_ACCOUNT", "6",
                List.of("SERVICE_ACCOUNT"), "service");

        assertEquals("human:ENTERPRISE_ADMIN:3", human.auditCaller());
        assertEquals("service:SERVICE_ACCOUNT:6", service.auditCaller());
        assertEquals("human:OPS_ADMIN:-", new TenantContext("platform", "OPS_ADMIN").auditCaller());
    }

    @Test
    void serviceAccountHasNoWritePermission() {
        for (String permission : List.of(
                Permissions.METRIC_WRITE, Permissions.ENTERPRISE_WRITE, Permissions.PRODUCT_WRITE,
                Permissions.ORDER_CREATE, Permissions.ORDER_APPROVE, Permissions.TICKET_CREATE,
                Permissions.TICKET_ASSIGN, Permissions.TICKET_TRANSITION, Permissions.TICKET_RATE,
                Permissions.USER_MANAGE)) {
            assertFalse(Permissions.allowedRoles(permission).contains(Roles.SERVICE_ACCOUNT),
                    "service account must not hold write permission " + permission);
        }
        assertTrue(Permissions.allowedRoles(Permissions.METRIC_READ).contains(Roles.SERVICE_ACCOUNT));
        assertTrue(Roles.KNOWN.contains(Roles.SERVICE_ACCOUNT));
        assertFalse(Roles.PLATFORM.contains(Roles.SERVICE_ACCOUNT),
                "service account is tenant-scoped, not a global platform role");
        assertEquals(2, Roles.strictness(Roles.SERVICE_ACCOUNT));
    }
}

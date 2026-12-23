package com.enterpriseops.platform.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Agent 后台服务凭证：读写分离，不继承人类管理员权限。 */
class AgentServiceRoleTest {

    @Test
    void agentRolesAreKnownTenantScopedServiceRoles() {
        assertTrue(Roles.KNOWN.contains(Roles.AGENT_READER));
        assertTrue(Roles.KNOWN.contains(Roles.AGENT_WRITER));
        assertFalse(Roles.PLATFORM.contains(Roles.AGENT_READER));
        assertFalse(Roles.PLATFORM.contains(Roles.AGENT_WRITER));
        assertEquals(2, Roles.strictness(Roles.AGENT_READER));
        assertEquals(2, Roles.strictness(Roles.AGENT_WRITER));
        assertTrue(Roles.isServiceRole(Roles.AGENT_READER));
        assertTrue(Roles.isServiceRole(Roles.AGENT_WRITER));
        assertFalse(Roles.isServiceRole(Roles.OPS_ADMIN));
    }

    @Test
    void readerCanReadMetricsButCannotCreateTicket() {
        assertTrue(Permissions.allowedRoles(Permissions.METRIC_READ).contains(Roles.AGENT_READER));
        assertTrue(Permissions.allowedRoles(Permissions.ANALYTICS_READ).contains(Roles.AGENT_READER));
        assertFalse(Permissions.allowedRoles(Permissions.TICKET_CREATE).contains(Roles.AGENT_READER));
    }

    @Test
    void writerCanCreateTicketButCannotReadAdminMetricsTemplate() {
        assertTrue(Permissions.allowedRoles(Permissions.TICKET_CREATE).contains(Roles.AGENT_WRITER));
        assertFalse(Permissions.allowedRoles(Permissions.METRIC_TEMPLATE_READ).contains(Roles.AGENT_WRITER));
        assertFalse(Permissions.allowedRoles(Permissions.ANALYTICS_READ).contains(Roles.AGENT_WRITER));
        assertFalse(Permissions.allowedRoles(Permissions.TICKET_TRANSITION).contains(Roles.AGENT_WRITER));
    }
}

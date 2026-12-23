package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.RuntimeAnomaly;
import com.enterpriseops.platform.security.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentRuntimeAnomalyServiceTest {

    private final RuntimeAnomalyDetectionStore store = mock(RuntimeAnomalyDetectionStore.class);
    private final AgentRuntimeAnomalyService service = new AgentRuntimeAnomalyService(store, new ObjectMapper());

    @Test
    void platformRolesSeeLatestDetectedSnapshot() {
        when(store.loadLatestCases()).thenReturn(List.of(row()));
        List<?> result = service.list(new TenantContext("platform", "OPS_ADMIN", "1"));
        assertEquals(1, result.size());
        verify(store).loadLatestCases();
    }

    @Test
    void serviceAgentAlsoReadsLatestDetectedSnapshot() {
        when(store.loadLatestCases()).thenReturn(List.of(row()));
        assertEquals(1, service.list(new TenantContext("platform", "SERVICE_AGENT", "4")).size());
    }

    @Test
    void enterpriseRolesDoNotSeePlatformLevelDetections() {
        assertTrue(service.list(new TenantContext("1", "ENTERPRISE_ADMIN", "3")).isEmpty());
        verify(store, never()).loadLatestCases();
    }

    @Test
    void customerManagersDoNotSeePlatformLevelDetections() {
        assertTrue(service.list(new TenantContext("platform", "CUSTOMER_MANAGER", "2")).isEmpty());
        verify(store, never()).loadLatestCases();
    }

    private RuntimeAnomaly row() {
        RuntimeAnomaly row = new RuntimeAnomaly();
        row.setCaseId("RT-SLA-01");
        row.setMetricId("ticket_sla_breach_rate");
        row.setMetricName("SLA超期率");
        row.setScopeJson("{\"region\":\"华东\"}");
        row.setSymptomText("test");
        return row;
    }
}

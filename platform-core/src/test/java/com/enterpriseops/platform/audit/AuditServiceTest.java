package com.enterpriseops.platform.audit;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.QueryAudit;
import com.enterpriseops.platform.gateway.mapper.AuditMapper;
import com.enterpriseops.platform.service.GatewayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditServiceTest {

    private AuditEvent event() {
        return new AuditEvent("req-1", "tenant-1", "human:OPS_ADMIN:1", 1L,
                "SELECT 1", null, "PASS", null, 0, 1, null);
    }

    @Test
    void findsAuditRecordsWithTheProvidedFilters() {
        AuditMapper mapper = mock(AuditMapper.class);
        List<QueryAudit> expected = List.of(new QueryAudit());
        LocalDateTime from = LocalDateTime.now().minusDays(1);
        LocalDateTime to = LocalDateTime.now();
        when(mapper.find("tenant-a", "req-1", from, to, 20, 0)).thenReturn(expected);
        when(mapper.count("tenant-a", "req-1", from, to)).thenReturn(1L);

        AuditService service = new AuditService(mapper);

        PageResult<QueryAudit> result = service.find("tenant-a", "req-1", from, to, 1, 20);
        assertEquals(expected, result.items());
    }

    @Test
    void rejectsAuditWindowsLongerThanThirtyDays() {
        AuditMapper mapper = mock(AuditMapper.class);
        AuditService service = new AuditService(mapper);
        LocalDateTime to = LocalDateTime.now();
        LocalDateTime from = to.minusDays(31);

        assertThrows(GatewayException.class,
                () -> service.find(null, null, from, to, 1, 20));
    }

    @Test
    void recordWritesDirectlyToQueryAudit() {
        AuditMapper mapper = mock(AuditMapper.class);
        AuditService service = new AuditService(mapper);
        AuditEvent event = event();

        service.record(event);

        verify(mapper).insert(event);
    }

    @Test
    void recordFailureDoesNotBreakQueryPathAndCountsLostAudit() {
        AuditMapper mapper = mock(AuditMapper.class);
        doThrow(new RuntimeException("db down")).when(mapper).insert(org.mockito.ArgumentMatchers.any());
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditService service = new AuditService(mapper, registry);

        assertDoesNotThrow(() -> service.record(event()));
        assertDoesNotThrow(() -> service.record(event()));

        assertEquals(2.0, registry.get("audit.lost").counter().count());
    }
}

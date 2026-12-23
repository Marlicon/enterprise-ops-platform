package com.enterpriseops.platform.service;

import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.security.RowLevelPolicyInjector;
import com.enterpriseops.platform.security.TenantContext;
import com.enterpriseops.platform.parser.AstNormalizer;
import com.enterpriseops.platform.parser.SqlPolicyValidator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

class QueryServiceTest {

    @Test
    void compilesSecuresAndExecutesStructuredQuery() {
        MetricService metricService = mock(MetricService.class);
        MetricDefinition metric = new MetricDefinition();
        metric.setMetricName("orders_by_channel");
        metric.setVersion(1);
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[\"status\"]");
        metric.setTimeDimension("created_at");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) AS total FROM sales_order " +
                "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        when(metricService.getEnabled("orders_by_channel")).thenReturn(metric);

        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        QuerySnapshotStore snapshotStore = mock(QuerySnapshotStore.class);
        QueryCostGate costGate = new QueryCostGate(jdbc, 100000);
        QueryRateLimiter rateLimiter = mock(QueryRateLimiter.class);
        AuditService auditService = mock(AuditService.class);
        when(jdbc.queryForList(anyString(),
                any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
                .thenAnswer(invocation -> ((String) invocation.getArgument(0)).startsWith("EXPLAIN ")
                        ? List.of(Map.of("rows", 3))
                        : List.of(Map.of("total", 3)));
        QueryService service = new QueryService(metricService, new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), jdbc, snapshotStore, costGate, rateLimiter, auditService,
                new SqlPolicyValidator(), new EquivalenceChecker(new AstNormalizer()), "tenant_id");

        QueryRequest request = new QueryRequest("req-1", "orders_by_channel", List.of("status"),
                List.of(new QueryRequest.QueryFilter("status", "=", "paid")),
                new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                100, "SELECT status, COUNT(*) AS total FROM sales_order " +
                "WHERE status = :status AND created_at BETWEEN :start AND :end " +
                "GROUP BY status LIMIT 100");

        QueryService.QueryResult result = service.execute(request, new TenantContext("tenant-a", "analyst"));

        assertEquals(1, result.rows().size());
        assertEquals(1, result.metricVersion());
        verify(snapshotStore).putIfAbsent("tenant:tenant-a", result);
        verify(auditService).record(any(com.enterpriseops.platform.audit.AuditEvent.class));
    }

    @Test
    void rejectsCandidateSqlWithDifferentMetricShape() {
        MetricService metricService = mock(MetricService.class);
        MetricDefinition metric = new MetricDefinition();
        metric.setMetricName("orders_by_channel");
        metric.setVersion(1);
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[]");
        metric.setTimeDimension("created_at");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) FROM sales_order " +
                "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        when(metricService.getEnabled("orders_by_channel")).thenReturn(metric);
        QueryService service = new QueryService(metricService, new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), mock(NamedParameterJdbcTemplate.class),
                mock(QuerySnapshotStore.class), mock(QueryCostGate.class), mock(QueryRateLimiter.class),
                mock(AuditService.class), new SqlPolicyValidator(),
                new EquivalenceChecker(new AstNormalizer()), "tenant_id");

        QueryRequest request = new QueryRequest("req-drift", "orders_by_channel", List.of("status"), List.of(),
                new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                100, "SELECT manager_id, COUNT(*) FROM sales_order " +
                "WHERE 1 = 1 AND created_at BETWEEN :start AND :end GROUP BY manager_id LIMIT 100");

        assertThrows(GatewayException.class,
                () -> service.execute(request, new TenantContext("tenant-a", "analyst")));
    }

    @Test
    void returnsCachedSnapshotWithoutLoadingMetricOrDatabase() {
        QuerySnapshotStore snapshotStore = mock(QuerySnapshotStore.class);
        QueryService.QueryResult cached = new QueryService.QueryResult(
                "req-1", "snapshot-1", 1, List.of(Map.of("total", 3)), 5);
        when(snapshotStore.get("tenant:tenant-a", "req-1")).thenReturn(Optional.of(cached));
        QueryRateLimiter rateLimiter = mock(QueryRateLimiter.class);
        QueryService service = new QueryService(mock(MetricService.class),
                new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), mock(NamedParameterJdbcTemplate.class),
                snapshotStore, mock(QueryCostGate.class), rateLimiter,
                mock(AuditService.class), mock(SqlPolicyValidator.class), mock(EquivalenceChecker.class), "tenant_id");

        QueryRequest request = new QueryRequest("req-1", "orders_by_channel", List.of(), List.of(),
                null, 100, null);

        assertEquals(cached, service.execute(request, new TenantContext("tenant-a", "analyst")));
        verify(rateLimiter).check("tenant:tenant-a");
    }

    @Test
    void waitsForSnapshotWhenAnotherRequestClaimedExecution() {
        QuerySnapshotStore snapshotStore = mock(QuerySnapshotStore.class);
        QueryService.QueryResult cached = new QueryService.QueryResult(
                "req-1", "snapshot-waited", 1, List.of(Map.of("total", 9)), 5);
        // 首次 get 未命中，占位失败（别人在执行），await 拿到快照
        when(snapshotStore.get("tenant:tenant-a", "req-1")).thenReturn(Optional.empty());
        when(snapshotStore.tryClaim("tenant:tenant-a", "req-1")).thenReturn(false);
        when(snapshotStore.awaitSnapshot("tenant:tenant-a", "req-1")).thenReturn(Optional.of(cached));
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);

        QueryService service = new QueryService(mock(MetricService.class),
                new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), jdbc,
                snapshotStore, mock(QueryCostGate.class), mock(QueryRateLimiter.class),
                mock(AuditService.class), mock(SqlPolicyValidator.class), mock(EquivalenceChecker.class), "tenant_id");

        QueryRequest request = new QueryRequest("req-1", "orders_by_channel", List.of(), List.of(),
                new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)), 100, null);

        assertEquals(cached, service.execute(request, new TenantContext("tenant-a", "analyst")));
        verify(jdbc, org.mockito.Mockito.never()).queryForList(anyString(),
                any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class));
        verify(snapshotStore, org.mockito.Mockito.never()).putIfAbsent(anyString(), any());
    }

    @Test
    void rejectsQueriesThatExceedScanBudget() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.startsWith("EXPLAIN "),
                any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
                .thenReturn(List.of(Map.of("rows", 200001)));
        QueryCostGate costGate = new QueryCostGate(jdbc, 100000);
        MetricService metricService = mock(MetricService.class);
        MetricDefinition metric = new MetricDefinition();
        metric.setMetricName("orders");
        metric.setVersion(1);
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[]");
        metric.setTimeDimension("created_at");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) FROM sales_order " +
                "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        when(metricService.getEnabled("orders")).thenReturn(metric);
        AuditService auditService = mock(AuditService.class);
        QueryService service = new QueryService(metricService, new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), jdbc, mock(QuerySnapshotStore.class), costGate,
                mock(QueryRateLimiter.class), auditService, new SqlPolicyValidator(),
                new EquivalenceChecker(new AstNormalizer()), "tenant_id");

        QueryRequest request = new QueryRequest("req-cost", "orders", List.of("status"), List.of(),
                new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                100, null);

        assertThrows(GatewayException.class,
                () -> service.execute(request, new TenantContext("tenant-a", "analyst")));
        ArgumentCaptor<com.enterpriseops.platform.audit.AuditEvent> auditCaptor =
                ArgumentCaptor.forClass(com.enterpriseops.platform.audit.AuditEvent.class);
        verify(auditService).record(auditCaptor.capture());
        assertEquals("COST_REJECTED", auditCaptor.getValue().verdict());
    }

    @Test
    void rejectsMissingTimeRangeBeforeDatabaseExecution() {
        QueryService service = new QueryService(mock(MetricService.class), new MetricCompiler(new ObjectMapperFactory().mapper()),
                new RowLevelPolicyInjector(), mock(NamedParameterJdbcTemplate.class),
                mock(QuerySnapshotStore.class), mock(QueryCostGate.class),
                mock(QueryRateLimiter.class), mock(AuditService.class), mock(SqlPolicyValidator.class),
                mock(EquivalenceChecker.class), "tenant_id");

        QueryRequest request = new QueryRequest("req-1", "orders_by_channel", List.of(), List.of(),
                null, 100, null);

        assertThrows(GatewayException.class,
                () -> service.execute(request, new TenantContext("tenant-a", "analyst")));
    }

    private static final class ObjectMapperFactory {
        private com.fasterxml.jackson.databind.ObjectMapper mapper() {
            return new com.fasterxml.jackson.databind.ObjectMapper();
        }
    }
}

package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.AuditEvent;
import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.parser.AstNormalizer;
import com.enterpriseops.platform.parser.SqlPolicyValidator;
import com.enterpriseops.platform.security.RowLevelPolicyInjector;
import com.enterpriseops.platform.security.TenantContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证成本闸门漏过时的硬兜底：
 * JDBC 抛 QueryTimeoutException → 转成 QUERY_TIMEOUT 业务错误 + 审计记 TIMEOUT。
 */
class QueryTimeoutTest {

    @Test
    void jdbcTimeout_becomesQueryTimeout_withAuditVerdict() {
        MetricService metricService = mock(MetricService.class);
        MetricDefinition metric = new MetricDefinition();
        metric.setMetricName("orders_by_channel");
        metric.setVersion(1);
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[]");
        metric.setTimeDimension("created_at");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) AS total FROM sales_order " +
                "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        when(metricService.getEnabled("orders_by_channel")).thenReturn(metric);

        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        // EXPLAIN 放行（rows 小），真实执行超时。
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class)))
                .thenAnswer(invocation -> ((String) invocation.getArgument(0)).startsWith("EXPLAIN ")
                        ? List.of(Map.of("rows", 100))
                        : java.util.List.of());
        doThrow(new QueryTimeoutException("Statement exceeded 5s"))
                .when(jdbc).queryForList(
                        argThat(sql -> !sql.startsWith("EXPLAIN ")),
                        any(SqlParameterSource.class));

        AuditService auditService = mock(AuditService.class);
        QueryService service = new QueryService(metricService,
                new MetricCompiler(new com.fasterxml.jackson.databind.ObjectMapper()),
                new RowLevelPolicyInjector(), jdbc, mock(QuerySnapshotStore.class),
                new QueryCostGate(jdbc, 100000), mock(QueryRateLimiter.class), auditService,
                new SqlPolicyValidator(), new EquivalenceChecker(new AstNormalizer()), "tenant_id");

        QueryRequest request = new QueryRequest("req-timeout", "orders_by_channel", List.of("status"),
                List.of(), new QueryRequest.TimeRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)),
                100, null);

        GatewayException ex = assertThrows(GatewayException.class,
                () -> service.execute(request, new TenantContext("tenant-a", "analyst")));
        assertEquals(ErrorCode.QUERY_TIMEOUT, ex.errorCode());

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(captor.capture());
        assertEquals("TIMEOUT", captor.getValue().verdict());
    }
}

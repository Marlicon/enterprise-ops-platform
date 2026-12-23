package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.AuditEvent;
import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.parser.AstNormalizer;
import com.enterpriseops.platform.parser.SqlPolicyValidator;
import com.enterpriseops.platform.security.FieldMasker;
import com.enterpriseops.platform.security.RowLevelPolicyInjector;
import com.enterpriseops.platform.security.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M4 结果缓存在 QueryService 中的接入语义：
 * 命中 → 不跑 cost gate / 不执行 SQL；未命中 → 单飞回源并写缓存；等待者 → 复用重建结果；
 * 带数据范围的角色 → bypass（不读不写共享缓存）。
 */
class QueryServiceResultCacheTest {

    private MetricService metricService;
    private QueryResultCache cache;
    private NamedParameterJdbcTemplate jdbc;
    private QuerySnapshotStore snapshotStore;
    private AuditService auditService;
    private QueryCostGate costGate;
    private QueryRateLimiter rateLimiter;
    private QueryService service;
    private QueryRequest request;
    private MetricDefinition metric;
    private List<Map<String, Object>> dbRows;
    private TenantContext ops;

    @BeforeEach
    void setUp() {
        metricService = mock(MetricService.class);
        metric = new MetricDefinition();
        metric.setId(1L);
        metric.setMetricName("sales_order_count");
        metric.setVersion(2);
        metric.setAllowedDimensions("[\"region\",\"stat_date\"]");
        metric.setAllowedFilters("[\"region\"]");
        metric.setTimeDimension("stat_date");
        metric.setSqlTemplate("SELECT {groupBy}, SUM(value) AS total FROM agent_metric_daily_dim " +
                "WHERE metric_id = 'sales_order_count' AND {filters} AND {timeRange} " +
                "GROUP BY {groupBy} LIMIT {limit}");
        when(metricService.getEnabled("sales_order_count")).thenReturn(metric);

        dbRows = List.of(Map.of("region", "华东", "total", 864));
        jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class))).thenReturn(dbRows);
        snapshotStore = mock(QuerySnapshotStore.class);
        when(snapshotStore.get(anyString(), anyString())).thenReturn(Optional.empty());
        when(snapshotStore.bindRequestFingerprint(anyString(), anyString(), anyString())).thenReturn(true);
        when(snapshotStore.tryClaim(anyString(), anyString())).thenReturn(true);
        auditService = mock(AuditService.class);
        costGate = mock(QueryCostGate.class);
        rateLimiter = mock(QueryRateLimiter.class);
        cache = mock(QueryResultCache.class);
        // 2026-12-22 成本准入：默认让 mock 的缓存候选回到旧的“值得缓存”路径；
        // 专门的便宜查询 bypass 用例单独把 isCostWorthy 设为 false。
        when(cache.isCostWorthy(anyLong(), anyDouble())).thenReturn(true);
        when(costGate.checkWithEstimate(anyString(), any()))
                .thenReturn(new QueryCostGate.Estimate(12000L, 9000.0));

        service = new QueryService(metricService, new MetricCompiler(new ObjectMapper()),
                new RowLevelPolicyInjector(), jdbc, snapshotStore, costGate, rateLimiter, auditService,
                new SqlPolicyValidator(), new EquivalenceChecker(new AstNormalizer()), new FieldMasker(),
                QueryStageTimers.forTest(), new RequestCanonicalizer(), cache, "enterprise_id");

        request = new QueryRequest("req-1", "sales_order_count", List.of("region"), List.of(),
                new QueryRequest.TimeRange(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)),
                100, null);
        ops = new TenantContext("platform", "OPS_ADMIN", "101", List.of("OPS_ADMIN"), "human");
    }

    @Test
    void cacheHitReturnsCachedRowsWithoutCostGateOrSql() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.lookup("ck-1")).thenReturn(Optional.of(
                new QueryResultCache.CachedResult(dbRows, false)));

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(1, result.rows().size());
        assertEquals(864, result.rows().get(0).get("total"));
        assertEquals(2, result.metricVersion());
        assertEquals("req-1", result.requestId());
        // 命中路径：不跑成本闸门、不执行 SQL、不抢重建、不计 load
        verify(costGate, never()).check(anyString(), any());
        verify(jdbc, never()).queryForList(anyString(), any(SqlParameterSource.class));
        verify(cache, never()).recordLoad();
        verify(cache, never()).tryClaim(anyString());
        // 仍然写幂等快照 + 审计 + 释放 requestId 占位
        verify(snapshotStore).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(event.capture());
        assertEquals("PASS", event.getValue().verdict());
        assertEquals("req-1", event.getValue().requestId());
        verify(snapshotStore).releaseClaim(anyString(), eq("req-1"));
    }

    @Test
    void cacheMissClaimsRebuildExecutesSqlAndPutsResult() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.lookup("ck-1")).thenReturn(Optional.empty());
        when(cache.tryClaim("ck-1")).thenReturn(new QueryResultCache.Claim(true, "tok-1"));

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(dbRows, result.rows());
        verify(costGate).checkWithEstimate(anyString(), any());
        verify(jdbc).queryForList(anyString(), any(SqlParameterSource.class));
        verify(cache).recordLoad();
        verify(cache).put(eq("ck-1"), anyList());
        verify(cache).releaseClaim("ck-1", "tok-1");
        verify(cache, never()).awaitValue(anyString());
        verify(snapshotStore).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
        verify(auditService).record(any(AuditEvent.class));
    }

    @Test
    void waiterServesRebuiltCacheWithoutTouchingDatabase() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.lookup("ck-1")).thenReturn(Optional.empty());
        when(cache.tryClaim("ck-1")).thenReturn(new QueryResultCache.Claim(false, null));
        when(cache.awaitValue("ck-1")).thenReturn(Optional.of(
                new QueryResultCache.CachedResult(dbRows, false)));

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(dbRows, result.rows());
        verify(jdbc, never()).queryForList(anyString(), any(SqlParameterSource.class));
        // 2026-12-22 成本准入：waiter 在 claim 之前也做一次轻量估算（EXPLAIN 有 TTL 缓存），
        // 但不执行 SQL、不写缓存、不重复 check；仍然命中重建结果。
        verify(costGate).checkWithEstimate(anyString(), any());
        verify(costGate, never()).check(anyString(), any());
        verify(cache, never()).recordLoad();
        verify(cache, never()).put(anyString(), anyList());
        verify(cache, never()).releaseClaim(anyString(), anyString());
        verify(snapshotStore).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
        verify(auditService).record(any(AuditEvent.class));
    }

    @Test
    void cheapQueryBypassesResultCacheAfterCostEstimate() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-cheap");
        when(cache.lookup("ck-cheap")).thenReturn(Optional.empty());
        when(costGate.checkWithEstimate(anyString(), any()))
                .thenReturn(new QueryCostGate.Estimate(7802L, 2327.08));
        when(cache.isCostWorthy(7802L, 2327.08)).thenReturn(false);

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(dbRows, result.rows());
        verify(costGate).checkWithEstimate(anyString(), any());
        verify(costGate, never()).check(anyString(), any());
        verify(cache).lookup("ck-cheap");
        verify(cache).recordBypass();
        verify(cache, never()).tryClaim(anyString());
        verify(cache, never()).recordLoad();
        verify(cache, never()).put(anyString(), anyList());
        verify(jdbc).queryForList(anyString(), any(SqlParameterSource.class));
        verify(auditService).record(any(AuditEvent.class));
    }

    @Test
    void preBypassedLightQuerySkipsAllCacheWorkAndCostEstimate() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.isPreBypassed(any(QueryRequest.class))).thenReturn(true);
        when(costGate.check(anyString(), any())).thenReturn(7802L);

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(dbRows, result.rows());
        verify(cache).recordBypass();
        verify(cache, never()).key(anyString(), anyInt(), any(QueryRequest.class));
        verify(cache, never()).lookup(anyString());
        verify(cache, never()).tryClaim(anyString());
        verify(cache, never()).recordLoad();
        verify(cache, never()).put(anyString(), anyList());
        verify(costGate, never()).checkWithEstimate(anyString(), any());
        verify(costGate).check(anyString(), any());
        verify(jdbc).queryForList(anyString(), any(SqlParameterSource.class));
        verify(auditService).record(any(AuditEvent.class));
    }

    @Test
    void emptyResultSentinelHitReturnsEmptyRowsFromCache() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-empty");
        when(cache.lookup("ck-empty")).thenReturn(Optional.of(
                new QueryResultCache.CachedResult(List.of(), true)));

        QueryService.QueryResult result = service.execute(request, ops);

        assertTrue(result.rows().isEmpty());
        verify(jdbc, never()).queryForList(anyString(), any(SqlParameterSource.class));
        verify(costGate, never()).check(anyString(), any());
    }

    @Test
    void scopedRoleBypassesSharedResultCache() {
        when(cache.isEligible("CUSTOMER_MANAGER", "sales_order_count")).thenReturn(false);
        TenantContext manager = new TenantContext("1", "CUSTOMER_MANAGER", "102",
                List.of("CUSTOMER_MANAGER"), "human");

        QueryService.QueryResult result = service.execute(request, manager);

        assertEquals(dbRows, result.rows());
        verify(cache).recordBypass();
        verify(cache, never()).key(anyString(), anyInt(), any());
        verify(cache, never()).lookup(anyString());
        verify(cache, never()).tryClaim(anyString());
        verify(cache, never()).put(anyString(), anyList());
        verify(jdbc).queryForList(anyString(), any(SqlParameterSource.class));
    }

    @Test
    void cacheKeyUsesCurrentMetricVersionSoBumpedDefinitionIsANewKey() {
        metric.setVersion(3);
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(3), any(QueryRequest.class))).thenReturn("ck-v3");
        when(cache.lookup("ck-v3")).thenReturn(Optional.empty());
        when(cache.tryClaim("ck-v3")).thenReturn(new QueryResultCache.Claim(true, "tok-3"));

        service.execute(request, ops);

        verify(cache).key(eq("sales_order_count"), eq(3), any(QueryRequest.class));
        verify(cache, never()).lookup("ck-v2");
        verify(cache).put(eq("ck-v3"), anyList());
    }

    @Test
    void degradedClaimFallsBackToDatabase() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        // 模拟 Redis 故障（QueryResultCache 内部降级）：lookup 为空、claim 降级放行（无 token）→ 继续回源 DB
        when(cache.lookup("ck-1")).thenReturn(Optional.empty());
        when(cache.tryClaim("ck-1")).thenReturn(new QueryResultCache.Claim(true, null));

        QueryService.QueryResult result = service.execute(request, ops);

        assertEquals(dbRows, result.rows());
        verify(cache).recordLoad();
        verify(jdbc).queryForList(anyString(), any(SqlParameterSource.class));
        verify(snapshotStore).releaseClaim(anyString(), eq("req-1"));
    }

    // ---------------- M5：缓存命中快速路径（不进入查询隔离池） ----------------

    @Test
    void fastPathServesCacheHitWithoutTouchingIsolationPool() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.peek("ck-1")).thenReturn(Optional.of(new QueryResultCache.CachedResult(dbRows, false)));

        Optional<QueryService.QueryResult> result = service.tryServeCacheHit(request, ops);

        assertTrue(result.isPresent());
        assertEquals(864, result.get().rows().get(0).get("total"));
        assertEquals("req-1", result.get().requestId());
        verify(rateLimiter).check("actor:OPS_ADMIN:101");
        verify(snapshotStore).bindRequestFingerprint(eq("actor:OPS_ADMIN:101"), eq("req-1"), anyString());
        verify(snapshotStore).get(anyString(), eq("req-1"));
        verify(cache).recordHit(false);
        verify(cache, never()).lookup(anyString());
        verify(cache, never()).tryClaim(anyString());
        verify(snapshotStore, never()).tryClaim(anyString(), anyString());
        verify(snapshotStore).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
        verify(auditService).record(any(AuditEvent.class));
        verify(jdbc, never()).queryForList(anyString(), any(SqlParameterSource.class));
        verify(costGate, never()).check(anyString(), any());
    }

    @Test
    void fastPathMissReturnsEmptyWithoutConsumingQuotaOrCounters() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.peek("ck-1")).thenReturn(Optional.empty());

        assertTrue(service.tryServeCacheHit(request, ops).isEmpty());

        verify(metricService).getEnabled("sales_order_count");
        verify(rateLimiter, never()).check(anyString());
        verify(snapshotStore, never()).bindRequestFingerprint(anyString(), anyString(), anyString());
        verify(snapshotStore, never()).get(anyString(), anyString());
        verify(cache, never()).recordHit(anyBoolean());
        verify(cache, never()).lookup(anyString());
        verify(auditService, never()).record(any(AuditEvent.class));
    }

    @Test
    void fastPathSkipsCandidateSqlAndNonEligibleRequests() {
        QueryRequest withCandidate = new QueryRequest("req-c", "sales_order_count", List.of("region"),
                List.of(), new QueryRequest.TimeRange(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)),
                100, "SELECT region, SUM(value) AS total FROM agent_metric_daily_dim WHERE 1=1 GROUP BY region LIMIT 100");
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        assertTrue(service.tryServeCacheHit(withCandidate, ops).isEmpty());
        verify(cache, never()).peek(anyString());

        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(false);
        assertTrue(service.tryServeCacheHit(request, ops).isEmpty());
        verify(cache, never()).key(anyString(), anyInt(), any());
        verify(cache, never()).peek(anyString());
    }

    @Test
    void fastPathReturnsSnapshotWhenOneExists() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.peek("ck-1")).thenReturn(Optional.of(new QueryResultCache.CachedResult(dbRows, false)));
        QueryService.QueryResult snapshot = new QueryService.QueryResult(
                "req-1", "snap-old", 2, List.of(Map.of("region", "华东", "total", 1)), 3);
        when(snapshotStore.get(anyString(), eq("req-1"))).thenReturn(Optional.of(snapshot));

        Optional<QueryService.QueryResult> result = service.tryServeCacheHit(request, ops);

        assertTrue(result.isPresent());
        assertEquals("snap-old", result.get().snapshotId());
        verify(rateLimiter).check("actor:OPS_ADMIN:101");
        verify(cache, never()).recordHit(anyBoolean());
        verify(snapshotStore, never()).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
    }

    @Test
    void fastPathRejectsIdempotencyConflictOnCachedHit() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.peek("ck-1")).thenReturn(Optional.of(new QueryResultCache.CachedResult(dbRows, false)));
        when(snapshotStore.bindRequestFingerprint(anyString(), anyString(), anyString())).thenReturn(false);

        GatewayException error = org.junit.jupiter.api.Assertions.assertThrows(GatewayException.class,
                () -> service.tryServeCacheHit(request, ops));

        assertEquals(ErrorCode.IDEMPOTENCY_CONFLICT, error.errorCode());
        verify(cache, never()).recordHit(anyBoolean());
        verify(auditService).record(any(AuditEvent.class)); // blocked attempt 也留审计
    }

    @Test
    void fastPathHonorsRateLimitOnCachedHit() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-1");
        when(cache.peek("ck-1")).thenReturn(Optional.of(new QueryResultCache.CachedResult(dbRows, false)));
        doThrow(new GatewayException(ErrorCode.RATE_LIMITED, "query rate limit exceeded"))
                .when(rateLimiter).check("actor:OPS_ADMIN:101");

        GatewayException error = org.junit.jupiter.api.Assertions.assertThrows(GatewayException.class,
                () -> service.tryServeCacheHit(request, ops));

        assertEquals(ErrorCode.RATE_LIMITED, error.errorCode());
        verify(cache, never()).recordHit(anyBoolean());
        verify(snapshotStore, never()).putIfAbsent(anyString(), any(QueryService.QueryResult.class));
        verify(auditService).record(any(AuditEvent.class));
    }

    @Test
    void fastPathRecordsEmptySentinelHit() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.key(eq("sales_order_count"), eq(2), any(QueryRequest.class))).thenReturn("ck-empty");
        when(cache.peek("ck-empty")).thenReturn(Optional.of(new QueryResultCache.CachedResult(List.of(), true)));

        Optional<QueryService.QueryResult> result = service.tryServeCacheHit(request, ops);

        assertTrue(result.isPresent());
        assertTrue(result.get().rows().isEmpty());
        verify(cache).recordHit(true);
    }

    @Test
    void fastPathPreBypassedLightQuerySkipsMetricResolveAndPeek() {
        when(cache.isEligible("OPS_ADMIN", "sales_order_count")).thenReturn(true);
        when(cache.isPreBypassed(any(QueryRequest.class))).thenReturn(true);

        Optional<QueryService.QueryResult> result = service.tryServeCacheHit(request, ops);

        assertTrue(result.isEmpty());
        verify(metricService, never()).getEnabled(anyString());
        verify(cache, never()).key(anyString(), anyInt(), any(QueryRequest.class));
        verify(cache, never()).peek(anyString());
        verify(cache, never()).recordHit(anyBoolean());
    }
}

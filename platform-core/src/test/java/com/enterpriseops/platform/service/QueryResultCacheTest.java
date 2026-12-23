package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.dto.QueryRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QueryResultCacheTest {

    private static final Set<String> HOT_METRICS = Set.of("sales_order_count", "ticket_count");
    private static final String DATASET = "sentinelops_data_v2";

    private StringRedisTemplate redis;
    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> values;
    private SimpleMeterRegistry registry;
    private ObjectMapper mapper;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        registry = new SimpleMeterRegistry();
        mapper = new ObjectMapper();
    }

    private QueryResultCache cache(boolean enabled, long ttl, long jitter, long emptyTtl,
                                   long awaitTimeout, long poll, String datasetVersion) {
        return new QueryResultCache(redis, mapper, registry, enabled, ttl, jitter, emptyTtl,
                awaitTimeout, poll, 15, HOT_METRICS, datasetVersion);
    }

    private QueryResultCache cache() {
        return cache(true, 60, 10, 15, 300, 10, DATASET);
    }

    private QueryRequest request(String metric, List<String> groupBy, List<QueryRequest.QueryFilter> filters,
                                 LocalDate start, LocalDate end, int limit) {
        return new QueryRequest("req-1", metric, groupBy, filters, new QueryRequest.TimeRange(start, end), limit, null);
    }

    private QueryRequest base() {
        return request("sales_order_count", List.of("region"), List.of(), LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30), 100);
    }

    private double count(String name) {
        var c = registry.find(name).counter();
        return c == null ? 0.0 : c.count();
    }

    @Test
    void keyIncludesQuerySemanticsAndVersionsButNotUserOrRequestId() {
        QueryResultCache cache = cache();
        String base = cache.key("sales_order_count", 2, base());

        // 相同查询语义（不同 requestId）→ 同一 key
        QueryRequest otherRequestId = request("sales_order_count", List.of("region"), List.of(),
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 100);
        assertEquals(base, cache.key("sales_order_count", 2, otherRequestId));

        // 过滤条件顺序不影响 key；groupBy 顺序影响输出列顺序 → 必须区分
        QueryRequest f1 = request("sales_order_count", List.of("region"),
                List.of(new QueryRequest.QueryFilter("region", "eq", "华东"),
                        new QueryRequest.QueryFilter("industry", "EQ", "制造")),
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 100);
        QueryRequest f2 = request("sales_order_count", List.of("region"),
                List.of(new QueryRequest.QueryFilter("industry", "EQ", "制造"),
                        new QueryRequest.QueryFilter("region", "EQ", "华东")),
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 100);
        assertEquals(cache.key("sales_order_count", 2, f1), cache.key("sales_order_count", 2, f2));

        QueryRequest swapped = request("sales_order_count", List.of("industry", "region"), List.of(),
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 100);
        QueryRequest normal = request("sales_order_count", List.of("region", "industry"), List.of(),
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 100);
        assertNotEquals(cache.key("sales_order_count", 2, normal), cache.key("sales_order_count", 2, swapped));

        // 时间范围 / limit / 指标 / 口径版本 / datasetVersion 变化 → 不同 key
        assertNotEquals(base, cache.key("sales_order_count", 2,
                request("sales_order_count", List.of("region"), List.of(),
                        LocalDate.of(2026, 9, 2), LocalDate.of(2026, 9, 30), 100)));
        assertNotEquals(base, cache.key("sales_order_count", 2,
                request("sales_order_count", List.of("region"), List.of(),
                        LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 50)));
        assertNotEquals(base, cache.key("ticket_count", 2, base()));
        assertNotEquals(base, cache.key("sales_order_count", 3, base()));
        assertNotEquals(base, cache(true, 60, 10, 15, 300, 10, "sentinelops_data_v1")
                .key("sales_order_count", 2, base()));
        assertTrue(base.startsWith(QueryResultCache.KEY_PREFIX));
    }

    @Test
    void onlyPlatformScopeAndConfiguredHotMetricsAreEligible() {
        QueryResultCache cache = cache();
        assertTrue(cache.isEligible("OPS_ADMIN", "sales_order_count"));
        assertTrue(cache.isEligible("SERVICE_AGENT", "ticket_count"));
        assertFalse(cache.isEligible("CUSTOMER_MANAGER", "sales_order_count"));
        assertFalse(cache.isEligible("ENTERPRISE_ADMIN", "sales_order_count"));
        assertFalse(cache.isEligible("OPS_ADMIN", "ticket_sla_breach_rate"));
        assertFalse(cache(false, 60, 10, 15, 300, 10, DATASET).isEligible("OPS_ADMIN", "sales_order_count"));
    }

    @Test
    void costWorthyRequiresEstimatedQueryCostAtLeastThreshold() {
        QueryResultCache cache = cache();
        // v2 实测估算：便宜 KPI/日趋势/热力不走缓存；筛选维度与重查询才值得缓存。
        assertFalse(cache.isCostWorthy(7802, 2327.08));
        assertFalse(cache.isCostWorthy(60, 18.68));
        assertFalse(cache.isCostWorthy(337, 101.28));
        assertTrue(cache.isCostWorthy(75, 8626.98));
        assertTrue(cache.isCostWorthy(36114, 10768.71));
        assertTrue(cache.isCostWorthy(80760, 24080.58));
        // enabled=false 或阈值<=0 的边界
        assertFalse(cache(false, 60, 10, 15, 300, 10, DATASET).isCostWorthy(999999, 999999));
        QueryResultCache noCostFilter = new QueryResultCache(redis, mapper, registry, true,
                60, 10, 15, 300, 10, 15, HOT_METRICS, DATASET, 0.0);
        assertTrue(noCostFilter.isCostWorthy(1, 0.01));
        QueryResultCache stricter = new QueryResultCache(redis, mapper, registry, true,
                60, 10, 15, 300, 10, 15, HOT_METRICS, DATASET, 20000.0);
        assertFalse(stricter.isCostWorthy(36114, 10768.71));
        assertTrue(stricter.isCostWorthy(80760, 24080.58));
    }

    @Test
    void lightMetricUnfilteredQueriesPreBypassBeforeRedisOrExplain() {
        QueryResultCache cache = cache();
        LocalDate start = LocalDate.of(2026, 9, 1);
        LocalDate end = LocalDate.of(2026, 9, 30);
        assertTrue(cache.isPreBypassed(request("sales_order_count", List.of(), List.of(), start, end, 100)));
        assertTrue(cache.isPreBypassed(request("sales_order_count", List.of("stat_date"), List.of(), start, end, 100)));
        assertTrue(cache.isPreBypassed(request("ticket_count", List.of("region", "industry"), List.of(), start, end, 100)));
        // 带 filters 的筛选维度不能预 bypass：v2 cost≈8627，属于缓存可达的重查询。
        assertFalse(cache.isPreBypassed(request("sales_order_count", List.of("product"),
                List.of(new QueryRequest.QueryFilter("region", "EQ", "华东"),
                        new QueryRequest.QueryFilter("industry", "EQ", "制造")), start, end, 100)));
        // 重指标即使无 filters 也不能预 bypass：active/backlog 由 EXPLAIN 成本阈值判断。
        assertFalse(cache.isPreBypassed(request("active_contract_amount", List.of("region"), List.of(), start, end, 100)));
        assertFalse(cache.isPreBypassed(request("ticket_backlog_count", List.of("region"), List.of(), start, end, 100)));
        assertFalse(cache(false, 60, 10, 15, 300, 10, DATASET).isPreBypassed(
                request("sales_order_count", List.of(), List.of(), start, end, 100)));
    }

    @Test
    void lookupCountsHitMissEmptySentinelAndDegrade() throws Exception {
        QueryResultCache cache = cache();
        String key = "k";
        when(values.get(key)).thenReturn(null);
        assertTrue(cache.lookup(key).isEmpty());
        assertEquals(1.0, count("query.result_cache.miss"));

        String hitJson = mapper.writeValueAsString(new QueryResultCache.CachedResult(
                List.of(Map.of("total", 3)), false));
        when(values.get(key)).thenReturn(hitJson);
        Optional<QueryResultCache.CachedResult> hit = cache.lookup(key);
        assertTrue(hit.isPresent());
        assertEquals(3, hit.get().rows().get(0).get("total"));
        assertEquals(1.0, count("query.result_cache.hit"));
        assertEquals(0.0, count("query.result_cache.empty_hit"));

        String emptyJson = mapper.writeValueAsString(new QueryResultCache.CachedResult(List.of(), true));
        when(values.get(key)).thenReturn(emptyJson);
        Optional<QueryResultCache.CachedResult> empty = cache.lookup(key);
        assertTrue(empty.isPresent());
        assertTrue(empty.get().empty());
        assertEquals(2.0, count("query.result_cache.hit"));
        assertEquals(1.0, count("query.result_cache.empty_hit"));

        when(values.get(key)).thenThrow(new RuntimeException("redis down"));
        assertTrue(cache.lookup(key).isEmpty());
        assertEquals(1.0, count("query.result_cache.degrade"));
    }

    @Test
    void tryClaimUsesSetNxWithTokenAndFailsOpenOnRedisError() {
        QueryResultCache cache = cache();
        when(values.setIfAbsent(eq("query:result:claim:k"), anyString(), any(Duration.class))).thenReturn(true);
        QueryResultCache.Claim first = cache.tryClaim("k");
        assertTrue(first.acquired());
        assertNotNull(first.token());
        assertEquals(1.0, count("query.result_cache.claim"));
        verify(values).setIfAbsent(eq("query:result:claim:k"), eq(first.token()), eq(Duration.ofSeconds(15)));

        when(values.setIfAbsent(eq("query:result:claim:k2"), anyString(), any(Duration.class))).thenReturn(false);
        QueryResultCache.Claim second = cache.tryClaim("k2");
        assertFalse(second.acquired());
        assertNull(second.token());

        when(values.setIfAbsent(eq("query:result:claim:k3"), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));
        QueryResultCache.Claim degraded = cache.tryClaim("k3");
        assertTrue(degraded.acquired(), "Redis 故障应降级放行回源");
        assertNull(degraded.token(), "降级放行无需释放占位");
        assertEquals(1.0, count("query.result_cache.degrade"));
    }

    @Test
    void awaitValueReturnsWhenRebuildAppears() throws Exception {
        QueryResultCache cache = cache(true, 60, 10, 15, 500, 5, DATASET);
        String json = mapper.writeValueAsString(new QueryResultCache.CachedResult(List.of(Map.of("total", 7)), false));
        when(values.get("k")).thenReturn(null, null, json);
        Optional<QueryResultCache.CachedResult> value = cache.awaitValue("k");
        assertTrue(value.isPresent());
        assertEquals(7, value.get().rows().get(0).get("total"));
        assertEquals(1.0, count("query.result_cache.wait"));
        assertEquals(1.0, count("query.result_cache.wait_hit"));
        assertEquals(0.0, count("query.result_cache.wait_timeout"));
    }

    @Test
    void awaitValueTimesOutSoCallerCanFallBackToDatabase() {
        QueryResultCache cache = cache(true, 60, 10, 15, 60, 10, DATASET);
        when(values.get("k")).thenReturn(null);
        assertTrue(cache.awaitValue("k").isEmpty());
        assertEquals(1.0, count("query.result_cache.wait"));
        assertEquals(0.0, count("query.result_cache.wait_hit"));
        assertEquals(1.0, count("query.result_cache.wait_timeout"));
    }

    @Test
    void putUsesTtlJitterAndShorterEmptySentinelTtl() throws Exception {
        QueryResultCache cache = cache(true, 60, 10, 15, 300, 10, DATASET);
        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);

        cache.put("k", List.of(Map.of("total", 1)));
        verify(values).set(eq("k"), jsonCaptor.capture(), ttlCaptor.capture());
        long ttl = ttlCaptor.getValue().getSeconds();
        assertTrue(ttl >= 60 && ttl <= 70, "TTL 应在 [60,70] 带抖动：" + ttl);
        assertTrue(jsonCaptor.getValue().contains("\"empty\":false"));

        cache.put("k-empty", List.of());
        verify(values).set(eq("k-empty"), jsonCaptor.capture(), ttlCaptor.capture());
        assertEquals(15, ttlCaptor.getValue().getSeconds(), "空结果哨兵用更短 TTL");
        assertTrue(jsonCaptor.getValue().contains("\"empty\":true"));
    }

    @Test
    void putFailureIncrementsDegradeAndDoesNotThrow() {
        QueryResultCache cache = cache();
        doThrow(new RuntimeException("redis down")).when(values).set(anyString(), anyString(), any(Duration.class));
        assertDoesNotThrow(() -> cache.put("k", List.of(Map.of("total", 1))));
        assertEquals(1.0, count("query.result_cache.degrade"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void releaseClaimUsesCompareAndDeleteWithToken() {
        QueryResultCache cache = cache();
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(1L);
        cache.releaseClaim("k", "tok-1");
        verify(redis).execute(any(RedisScript.class), eq(List.of("query:result:claim:k")), eq("tok-1"));
        // 无 token（降级放行）不调用 Redis
        reset(redis);
        cache.releaseClaim("k", null);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), any(Object[].class));
    }

    @Test
    void peekIsCounterFreeAndRecordHitIsTheOnlyFastPathCounter() throws Exception {
        QueryResultCache cache = cache();
        when(values.get("k")).thenReturn(null);
        assertTrue(cache.peek("k").isEmpty());
        assertEquals(0.0, count("query.result_cache.miss"));

        when(values.get("k")).thenReturn(mapper.writeValueAsString(
                new QueryResultCache.CachedResult(List.of(Map.of("total", 1)), false)));
        assertTrue(cache.peek("k").isPresent());
        assertEquals(0.0, count("query.result_cache.hit"));
        assertEquals(0.0, count("query.result_cache.miss"));

        cache.recordHit(false);
        assertEquals(1.0, count("query.result_cache.hit"));
        assertEquals(0.0, count("query.result_cache.empty_hit"));
        cache.recordHit(true);
        assertEquals(2.0, count("query.result_cache.hit"));
        assertEquals(1.0, count("query.result_cache.empty_hit"));

        when(values.get("k")).thenThrow(new RuntimeException("redis down"));
        assertTrue(cache.peek("k").isEmpty());
        assertEquals(0.0, count("query.result_cache.degrade"), "peek 不记降级，留给回源路径的 lookup 计数");
    }
}

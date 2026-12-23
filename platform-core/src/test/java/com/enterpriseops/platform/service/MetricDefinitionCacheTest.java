package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.entity.MetricDefinition;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class MetricDefinitionCacheTest {

    private static final String KEY = "metric:def:sales_order_count";

    private StringRedisTemplate redis;
    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> values = mock(ValueOperations.class);
    private MeterRegistry registry;
    private ObjectMapper mapper;
    private MetricDefinitionCache cache;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        registry = new SimpleMeterRegistry();
        mapper = new ObjectMapper();
        cache = new MetricDefinitionCache(redis, mapper, registry);
    }

    private MetricDefinition metric() {
        MetricDefinition metric = new MetricDefinition();
        metric.setId(1L);
        metric.setMetricName("sales_order_count");
        metric.setDomain("SALES");
        metric.setBusinessDefinition("订单数");
        metric.setGrain("一条订单");
        metric.setTimeDimension("ordered_at");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) FROM sales_order WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[\"status\"]");
        metric.setOwner("sales-ops");
        metric.setVersion(1);
        metric.setStatus("ENABLED");
        return metric;
    }

    @Test
    void missWhenRedisReturnsNull() {
        when(values.get(KEY)).thenReturn(null);

        var lookup = cache.lookup("sales_order_count");

        assertFalse(lookup.hit());
        assertFalse(lookup.negative());
        assertNull(lookup.metric());
        assertEquals(1.0, registry.get("metric.cache.miss").counter().count());
    }

    @Test
    void hitReturnsRestoredMetric() throws Exception {
        MetricDefinition metric = metric();
        when(values.get(KEY)).thenReturn(mapper.writeValueAsString(MetricDefinitionCache.CachedMetric.from(metric)));

        var lookup = cache.lookup("sales_order_count");

        assertTrue(lookup.hit());
        assertFalse(lookup.negative());
        assertNotNull(lookup.metric());
        assertEquals("sales_order_count", lookup.metric().getMetricName());
        assertEquals("ordered_at", lookup.metric().getTimeDimension());
        assertEquals(1, lookup.metric().getVersion());
        assertEquals(1.0, registry.get("metric.cache.hit").counter().count());
    }

    @Test
    void negativeSentinelIsReportedAsHit() {
        when(values.get(KEY)).thenReturn("{\"negative\":true}");

        var lookup = cache.lookup("sales_order_count");

        assertTrue(lookup.hit());
        assertTrue(lookup.negative());
        assertNull(lookup.metric());
    }

    @Test
    void putAddsJitteredTtlWithinExpectedRange() {
        cache.put(metric());

        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(values).set(eq(KEY), anyString(), ttl.capture());
        assertFalse(ttl.getValue().minusSeconds(600).isNegative());
        assertTrue(ttl.getValue().minusSeconds(600).compareTo(Duration.ofSeconds(60)) <= 0);
    }

    @Test
    void evictDeletesKey() {
        cache.evict("sales_order_count");
        verify(redis).delete(KEY);
    }

    @Test
    void redisFailureDegradesWithoutThrowing() {
        when(values.get(KEY)).thenThrow(new RuntimeException("redis down"));

        var lookup = assertDoesNotThrow(() -> cache.lookup("sales_order_count"));

        assertFalse(lookup.hit());
        assertEquals(1.0, registry.get("metric.cache.degrade").counter().count());
    }
}

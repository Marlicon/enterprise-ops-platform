package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.MetricDefinitionRequest;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.gateway.mapper.MetricMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class MetricServiceCacheTest {

    private MetricMapper mapper;
    private MetricDefinitionCache cache;
    private MetricService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        mapper = mock(MetricMapper.class);
        cache = mock(MetricDefinitionCache.class);
        objectMapper = new ObjectMapper();
        service = new MetricService(mapper, objectMapper, cache);
        when(cache.lookup(anyString())).thenReturn(new MetricDefinitionCache.Lookup(false, false, null));
    }

    private MetricDefinition metric() {
        MetricDefinition metric = new MetricDefinition();
        metric.setId(1L);
        metric.setMetricName("sales_order_count");
        metric.setTimeDimension("ordered_at");
        metric.setVersion(1);
        metric.setStatus("ENABLED");
        return metric;
    }

    private MetricDefinitionRequest request() {
        return new MetricDefinitionRequest("SALES", "sales_order_count", "订单数", "一条订单",
                "ordered_at", "SELECT {groupBy}, COUNT(*) AS cnt FROM sales_order "
                + "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
                List.of("status"), List.of("status"), "sales-ops");
    }

    @Test
    void cacheHitSkipsDatabase() {
        when(cache.lookup("sales_order_count"))
                .thenReturn(new MetricDefinitionCache.Lookup(true, false, metric()));

        MetricDefinition result = service.getEnabled("sales_order_count");

        assertEquals("sales_order_count", result.getMetricName());
        verify(mapper, never()).findEnabledByName(anyString());
        verify(cache, never()).put(any());
    }

    @Test
    void cacheMissReadsDatabaseAndBackfills() {
        when(mapper.findEnabledByName("sales_order_count")).thenReturn(metric());

        MetricDefinition result = service.getEnabled("sales_order_count");

        assertEquals("sales_order_count", result.getMetricName());
        verify(mapper, times(1)).findEnabledByName("sales_order_count");
        verify(cache).put(any(MetricDefinition.class));
    }

    @Test
    void missingMetricWritesNegativeSentinel() {
        when(mapper.findEnabledByName("unknown")).thenReturn(null);

        GatewayException exception = assertThrows(GatewayException.class,
                () -> service.getEnabled("unknown"));

        assertEquals(ErrorCode.METRIC_NOT_FOUND, exception.errorCode());
        verify(cache).putNegative("unknown");
    }

    @Test
    void negativeCacheHitThrowsWithoutDatabase() {
        when(cache.lookup("unknown")).thenReturn(new MetricDefinitionCache.Lookup(true, true, null));

        assertThrows(GatewayException.class, () -> service.getEnabled("unknown"));

        verify(mapper, never()).findEnabledByName(anyString());
    }

    @Test
    void registerEvictsCacheAfterInsert() {
        service.register(request());

        verify(mapper).insert(any(MetricDefinition.class));
        verify(cache).evict("sales_order_count");
    }

    @Test
    void updateIncrementsVersionAndEvicts() {
        MetricDefinition existing = metric();
        when(mapper.findEnabledByName("sales_order_count")).thenReturn(existing);

        MetricDefinition result = service.update("sales_order_count", request());

        assertEquals(2, result.getVersion());
        verify(mapper).updateById((MetricDefinition) existing);
        verify(cache).evict("sales_order_count");
    }

    @Test
    void updateUnknownMetricThrows() {
        when(mapper.findEnabledByName("unknown")).thenReturn(null);

        GatewayException exception = assertThrows(GatewayException.class,
                () -> service.update("unknown", request()));

        assertEquals(ErrorCode.METRIC_NOT_FOUND, exception.errorCode());
        verify(mapper, never()).updateById(any(MetricDefinition.class));
        verify(cache, never()).evict(anyString());
    }

    @Test
    void registeredMetricReadsFreshFromDatabaseAfterNegativeSentinel() {
        // 先让该指标命中空值哨兵
        when(cache.lookup("sales_order_count"))
                .thenReturn(new MetricDefinitionCache.Lookup(true, true, null));
        assertThrows(GatewayException.class, () -> service.getEnabled("sales_order_count"));

        // 注册后 evict，后续读取应回源拿到新口径
        service.register(request());
        when(cache.lookup("sales_order_count"))
                .thenReturn(new MetricDefinitionCache.Lookup(false, false, null));
        when(mapper.findEnabledByName("sales_order_count")).thenReturn(metric());

        MetricDefinition result = service.getEnabled("sales_order_count");

        assertEquals("sales_order_count", result.getMetricName());
        verify(cache).evict("sales_order_count");
        verify(mapper).findEnabledByName("sales_order_count");
    }

    @Test
    void failedUpdateDoesNotEvictCache() {
        MetricDefinition existing = metric();
        when(mapper.findEnabledByName("sales_order_count")).thenReturn(existing);
        doThrow(new RuntimeException("db down")).when(mapper).updateById(any(MetricDefinition.class));

        GatewayException exception = assertThrows(GatewayException.class,
                () -> service.update("sales_order_count", request()));

        assertEquals(ErrorCode.INTERNAL_ERROR, exception.errorCode());
        verify(cache, never()).evict(anyString());
    }
}

package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 快照存储 / 限流器的可用性降级：Redis 故障时读降级为空、限流放行，
 * 查询网关的可用性不依赖缓存基础设施（与 caching-plan 第 5、10 节一致）。
 */
class RedisDependencyDegradationTest {

    @Test
    void snapshotReadFailsDegradesToEmptyInsteadOfThrowing() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenThrow(new RedisConnectionFailureException("redis down"));

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());

        Optional<QueryService.QueryResult> result =
                store.get("actor:OPS_ADMIN:1", "req-x");

        assertTrue(result.isEmpty(), "Redis 读失败应降级为空，让真实查询继续执行");
    }

    @Test
    void snapshotWriteFailsIsSkippedWithoutThrowing() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any()))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        QueryService.QueryResult result = new QueryService.QueryResult(
                "req-x", "snapshot-x", 1, List.of(Map.of("total", 3)), 5);

        assertDoesNotThrow(() -> store.putIfAbsent("actor:OPS_ADMIN:1", result),
                "Redis 写失败应跳过，不得阻断主链路");
    }

    @Test
    void rateLimiterFailsOpenWhenRedisIsDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        QueryRateLimiter limiter = new QueryRateLimiter(redis, 60);

        assertDoesNotThrow(() -> limiter.check("tenant-a"),
                "限流器 Redis 故障应 fail-open 放行，可用性优先");
    }
}

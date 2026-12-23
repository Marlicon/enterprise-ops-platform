package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 幂等占位的原子性与降级：抢到占位才能执行，Redis 故障 fail-open，
 * 等待者在快照就绪后拿到结果，超时后返回 empty 让调用方降级执行。
 */
class QuerySnapshotClaimTest {

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> mockOps(StringRedisTemplate redis) {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        return ops;
    }

    @SuppressWarnings("unchecked")
    @Test
    void claimIsAtomicSetIfAbsentWithTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mockOps(redis);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        assertTrue(store.tryClaim("tenant:a", "req-1"));

        verify(ops).setIfAbsent(eq("query:claim:tenant:a:req-1"), eq("1"), any(Duration.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void secondClaimerIsRejected() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mockOps(redis);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        assertFalse(store.tryClaim("tenant:a", "req-1"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void claimFailsOpenWhenRedisIsDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mockOps(redis);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        assertTrue(store.tryClaim("tenant:a", "req-1"), "Redis 故障应放行，占位不是可用性单点");
    }

    @SuppressWarnings("unchecked")
    @Test
    void awaitReturnsSnapshotWhenItAppears() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mockOps(redis);
        QueryService.QueryResult result = new QueryService.QueryResult(
                "req-1", "snap-1", 1, List.of(Map.of("total", 1)), 3);
        String json = new ObjectMapper().writeValueAsString(result);
        // 第一次读空，第二次读到快照
        when(ops.get(anyString())).thenReturn(null, json);

        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        Optional<QueryService.QueryResult> awaited = store.awaitSnapshot("tenant:a", "req-1");

        assertTrue(awaited.isPresent());
        assertEquals("snap-1", awaited.get().snapshotId());
    }

    @SuppressWarnings("unchecked")
    @Test
    void releaseDeletesClaimKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        mockOps(redis);
        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());

        store.releaseClaim("tenant:a", "req-1");

        verify(redis).delete("query:claim:tenant:a:req-1");
    }
}

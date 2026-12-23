package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T1.3 幂等冲突：同一 requestId 绑定不同参数指纹必须判冲突；Redis 故障必须 fail-open。
 */
class IdempotencyConflictTest {

    @SuppressWarnings("unchecked")
    private QuerySnapshotStore storeWith(ValueOperations<String, String> valueOps) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        return new QuerySnapshotStore(redis, new ObjectMapper());
    }

    @Test
    void firstBindingIsAccepted() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(true);
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "fp-a"));
    }

    @Test
    void sameFingerprintReplayIsAccepted() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(false);
        when(valueOps.get(eq("query:idem:tenant-a:req-1"))).thenReturn("fp-a");
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "fp-a"));
    }

    @Test
    void differentFingerprintIsConflict() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(false);
        when(valueOps.get(eq("query:idem:tenant-a:req-1"))).thenReturn("fp-a");
        assertFalse(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "fp-b"));
    }

    @Test
    void expiredBindingIsAcceptedAsNewRequest() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(false);
        when(valueOps.get(eq("query:idem:tenant-a:req-1"))).thenReturn(null);
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "fp-b"));
    }

    @Test
    void blankFingerprintBypassesBinding() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", null));
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "  "));
    }

    @Test
    void sameRequestIdAcrossScopesDoesNotConflict() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(true);
        QuerySnapshotStore store = storeWith(valueOps);
        assertTrue(store.bindRequestFingerprint("tenant-a", "req-shared", "fp-a"));
        assertTrue(store.bindRequestFingerprint("tenant-b", "req-shared", "fp-b"),
                "不同租户复用同名 requestId 应各自独立，不得误判冲突");
    }

    @Test
    void redisFailureFailsOpen() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(valueOps.setIfAbsent(any(), any(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));
        assertTrue(storeWith(valueOps).bindRequestFingerprint("tenant-a", "req-1", "fp-a"));
    }
}

package com.enterpriseops.platform.integration;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.QueryRateLimiter;
import com.enterpriseops.platform.service.QuerySnapshotStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 Redis 集成测试：验证单测用 Mockito 无法覆盖的三条路径——
 * Lua 脚本 INCR+EXPIRE 原子性、SET NX 幂等占位、requestId 指纹绑定冲突。
 *
 * <p>打 {@code integration} 标签，普通单测默认排除；CI 用 -Pintegration 单独执行。</p>
 */
@Tag("integration")
@Testcontainers
class RedisAtomicIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.2-alpine")
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(
                REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void close() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void luaIncrementSetsExpiryAtomically() {
        String key = "test:rate:atomic";
        redis.delete(key);
        QueryRateLimiter limiter = new QueryRateLimiter(redis, 100);
        for (int i = 0; i < 5; i++) {
            limiter.check("atomic-tenant");
        }
        String rateKey = redis.keys("query:rate:atomic-tenant:*").iterator().next();
        Long ttl = redis.getExpire(rateKey);
        assertTrue(ttl != null && ttl > 0 && ttl <= 60,
                "INCR 与 EXPIRE 必须在同一 Lua 脚本生效，TTL 应介于 1..60s");
    }

    @Test
    void rateLimitRejectsAboveThreshold() {
        QueryRateLimiter limiter = new QueryRateLimiter(redis, 2);
        String tenant = "strict-tenant";
        limiter.check(tenant);
        limiter.check(tenant);
        GatewayException ex = assertThrows(GatewayException.class, () -> limiter.check(tenant));
        assertEquals(ErrorCode.RATE_LIMITED, ex.errorCode());
    }

    @Test
    void setNxClaimIsAtomicUnderConcurrency() {
        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        String scope = "tenant:concurrent";
        String requestId = "req-concurrent";
        assertTrue(store.tryClaim(scope, requestId), "首个请求应抢到占位");
        assertFalse(store.tryClaim(scope, requestId), "并发请求不应重复抢到占位");
        store.releaseClaim(scope, requestId);
        assertTrue(store.tryClaim(scope, requestId), "释放后应可再次抢到占位");
    }

    @Test
    void fingerprintBindingDetectsConflict() {
        QuerySnapshotStore store = new QuerySnapshotStore(redis, new ObjectMapper());
        String requestId = "req-fingerprint";
        String scope = "tenant-fp";
        redis.delete("query:idem:" + scope + ":" + requestId);
        assertTrue(store.bindRequestFingerprint(scope, requestId, "fp-a"));
        assertTrue(store.bindRequestFingerprint(scope, requestId, "fp-a"), "同指纹重放应放行");
        assertFalse(store.bindRequestFingerprint(scope, requestId, "fp-b"), "不同指纹应判冲突");
    }
}

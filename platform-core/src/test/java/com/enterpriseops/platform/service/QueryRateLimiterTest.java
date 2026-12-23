package com.enterpriseops.platform.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QueryRateLimiterTest {

    @Test
    void rejectsTheRequestAfterTheConfiguredQuota() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(3L);

        QueryRateLimiter limiter = new QueryRateLimiter(redis, 2);

        assertThrows(GatewayException.class, () -> limiter.check("tenant-a"));
    }

    @Test
    void passesLuaScriptWithKeyAndWindowArgument() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(1L);

        QueryRateLimiter limiter = new QueryRateLimiter(redis, 60);
        limiter.check("tenant-a");

        org.mockito.Mockito.verify(redis).execute(
                org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(),
                org.mockito.ArgumentMatchers.eq("60"));
    }
}

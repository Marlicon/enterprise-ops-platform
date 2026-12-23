package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 按租户限制一分钟内的查询次数。
 *
 * <p>原子性：INCR 与 EXPIRE 放在同一个 Lua 脚本里执行。分开调用时，如果 INCR 成功
 * 但进程/网络在 EXPIRE 之前中断，key 会永不过期，该租户从此被永久限流。Redis 单线程
 * 执行整个脚本，不存在"只做了一半"的中间态。</p>
 *
 * <p>可用性优先：Redis 不可用时熔断为放行（fail-open），避免限流器本身的故障
 * 把查询网关拖垮——限流是保护性组件，不应该是可用性的单点。降级的判断留日志可查。</p>
 *
 * <p>已知边界：这里用的是固定窗口（key 按分钟取整），窗口边界可能出现两倍流量的突刺。
 * 本项目的定位是防误用而不是精确计费，固定窗口够用；如需严格配额再换滑动窗口。</p>
 */
@Component
public class QueryRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(QueryRateLimiter.class);

    private static final RedisScript<Long> INCREMENT_AND_EXPIRE = new DefaultRedisScript<>(
            "local current = redis.call('INCR', KEYS[1]) " +
            "if current == 1 then " +
            "  redis.call('EXPIRE', KEYS[1], ARGV[1]) " +
            "end " +
            "return current", Long.class);

    private static final long WINDOW_SECONDS = 60;

    private final StringRedisTemplate redisTemplate;
    private volatile long maxRequestsPerMinute;

    public QueryRateLimiter(StringRedisTemplate redisTemplate,
                            @Value("${query.rate-limit.max-requests-per-minute:60}")
                            long maxRequestsPerMinute) {
        this.redisTemplate = redisTemplate;
        this.maxRequestsPerMinute = maxRequestsPerMinute;
    }

    /** 动态生效：由配置变更监听调用；传 null 表示保持当前值。 */
    public void setMaxRequestsPerMinute(Long maxRequests) {
        if (maxRequests != null && maxRequests > 0) {
            this.maxRequestsPerMinute = maxRequests;
        }
    }

    public void check(String tenantId) {
        String key = "query:rate:" + tenantId + ":" + (System.currentTimeMillis() / 60000);
        try {
            Long count = redisTemplate.execute(INCREMENT_AND_EXPIRE, List.of(key),
                    Long.toString(WINDOW_SECONDS));
            if (count != null && count > maxRequestsPerMinute) {
                throw new GatewayException(ErrorCode.RATE_LIMITED,
                        "query rate limit exceeded");
            }
        } catch (GatewayException exception) {
            throw exception;
        } catch (Exception exception) {
            // fail-open：限流器不可用时放行，可用性优先；记录一次即可（不刷日志）。
            log.warn("rate limiter degraded: falling back to allow for tenant {}", tenantId);
        }
    }
}

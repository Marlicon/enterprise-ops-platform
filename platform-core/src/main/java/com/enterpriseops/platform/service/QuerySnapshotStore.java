package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 保存查询结果快照，保证同一个 requestId 在短时间内幂等。
 *
 * <p>可用性优先：Redis 不可用时读降级为空（继续执行真实查询），写失败仅记录日志不阻断主链路；
 * 与审计「尽力而为」的哲学一致，查询网关的可用性不依赖缓存基础设施。</p>
 */
@Component
public class QuerySnapshotStore {

    private static final Logger log = LoggerFactory.getLogger(QuerySnapshotStore.class);
    private static final Duration TTL = Duration.ofMinutes(5);
    /** 占位 key 与快照同 TTL：占位在，快照必在；一起过期才算新请求。 */
    private static final Duration CLAIM_TTL = Duration.ofMinutes(5);
    /** 未抢到占位的请求最多等多久，对齐 JDBC 执行超时（5s）。 */
    private static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(6);
    private static final long AWAIT_POLL_MS = 20;
    /** requestId→参数指纹 绑定表 TTL，与快照同窗；防止同一 ID 换参数被当作合法重放。 */
    private static final Duration REQUEST_BIND_TTL = Duration.ofMinutes(5);
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public QuerySnapshotStore(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public Optional<QueryService.QueryResult> get(String scopeKey, String requestId) {
        try {
            String json = redisTemplate.opsForValue().get(key(scopeKey, requestId));
            if (json == null) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, QueryService.QueryResult.class));
        } catch (Exception exception) {
            // 降级语义：读不到快照就当没有，让真实查询继续执行，可用性优先于幂等。
            log.warn("query snapshot read degraded, requestId={}", requestId, exception);
            return Optional.empty();
        }
    }

    public void putIfAbsent(String scopeKey, QueryService.QueryResult result) {
        try {
            String json = objectMapper.writeValueAsString(result);
            redisTemplate.opsForValue().setIfAbsent(key(scopeKey, result.requestId()), json, TTL);
        } catch (Exception exception) {
            // 快照写失败不阻断查询：下次重放会重建同尺寸快照，属尽力而为。
            log.warn("query snapshot write skipped, requestId={}", result.requestId(), exception);
        }
    }

    /**
     * 原子占位：返回 true 表示当前请求抢到了执行权，false 表示已有同 key 请求在执行。
     *
     * <p>用 SET NX 而非"先读后写"，把判重和执行权绑定成一次原子操作。
     * Redis 故障时 fail-open 返回 true，让查询照常执行——占位是优化，不是可用性单点。</p>
     */
    /**
     * 把 requestId 原子绑定到参数指纹。返回 true 表示绑定一致 / 首次绑定，false 表示同一
     * requestId 已被另一组参数占用（幂等冲突），调用方应抛 IDEMPOTENCY_CONFLICT。
     *
     * <p>用 SET NX 保证并发下只有一个指纹能被记录；再读回比对判断是否冲突。
     * Redis 故障时 fail-open 返回 true，与快照/占位的可用性取舍保持一致。
     * fingerprint 为空（兼容构造或该请求未启用规范化）时直接放行。</p>
     */
    public boolean bindRequestFingerprint(String scopeKey, String requestId, String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank() || requestId == null || requestId.isBlank()) {
            return true;
        }
        try {
            // 绑定键纳入 scope（含租户），与快照键同域：跨租户复用同名 requestId 各自独立，
            // 只在「同一作用域内同 ID 换参数」时判冲突。
            String bindKey = "query:idem:" + scopeKey + ":" + requestId;
            Boolean inserted = redisTemplate.opsForValue()
                    .setIfAbsent(bindKey, fingerprint, REQUEST_BIND_TTL);
            if (Boolean.TRUE.equals(inserted)) {
                return true;
            }
            String existing = redisTemplate.opsForValue().get(bindKey);
            // 极端竞态：绑定键刚好过期，视为新请求放行。
            return existing == null || fingerprint.equals(existing);
        } catch (Exception exception) {
            log.warn("query idempotency bind degraded, requestId={}", requestId, exception);
            return true;
        }
    }

    public boolean tryClaim(String scopeKey, String requestId) {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(claimKey(scopeKey, requestId), "1", CLAIM_TTL);
            return Boolean.TRUE.equals(acquired);
        } catch (Exception exception) {
            log.warn("query snapshot claim degraded, requestId={}", requestId, exception);
            return true;
        }
    }

    /** 释放执行权：查询结束（成功或失败）后删除占位，让等待者不再空等。 */
    public void releaseClaim(String scopeKey, String requestId) {
        try {
            redisTemplate.delete(claimKey(scopeKey, requestId));
        } catch (Exception exception) {
            // 删除失败靠 TTL 兜底，不阻断主链路。
            log.warn("query snapshot claim release skipped, requestId={}", requestId, exception);
        }
    }

    /**
     * 等待另一个请求写入快照，最多 {@link #AWAIT_TIMEOUT}。
     * 超时返回 empty，调用方应降级为自行执行，避免被卡住的执行永久阻塞。
     */
    public Optional<QueryService.QueryResult> awaitSnapshot(String scopeKey, String requestId) {
        long deadline = System.currentTimeMillis() + AWAIT_TIMEOUT.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Optional<QueryService.QueryResult> cached = get(scopeKey, requestId);
            if (cached.isPresent()) {
                return cached;
            }
            try {
                Thread.sleep(AWAIT_POLL_MS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private String key(String scopeKey, String requestId) {
        return "query:snapshot:" + scopeKey + ":" + requestId;
    }

    private String claimKey(String scopeKey, String requestId) {
        return "query:claim:" + scopeKey + ":" + requestId;
    }
}

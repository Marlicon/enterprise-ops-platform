package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.security.Roles;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * M4 查询结果缓存（Redis，跨请求共享）。
 *
 * <p>键：`query:result:v1:<sha256>`，摘要只含「会改变结果」的查询语义：datasetVersion、指标名、
 * 指标口径版本、groupBy（顺序敏感）、filters（按 field|op|value 排序后规范化）、timeRange、limit。
 * **不含用户 / 租户**：只有平台级作用域（OPS_ADMIN / SERVICE_AGENT，无行级租户谓词）才允许
 * 命中/写入共享结果缓存；客户经理、企业管理员等带数据范围的角色一律 bypass，绝不跨作用域复用。</p>
 *
 * <p>只对实测重复率高的指标启用（`query.cache.enabled-metrics`，默认 M2/M3 四个看板指标）。</p>
 *
 * <p><b>按查询代价准入（M4 优化）</b>：指标白名单只是粗筛；命中/回源前还要看
 * {@code QueryCostGate} 的 EXPLAIN 估算。只有 {@code query_cost >= query.cache.min-estimated-cost}
 * （默认 5000）的查询才写入/读取结果缓存；KPI 单行、日趋势等便宜查询直接 bypass，
 * 避免省下的 SQL 时间小于 Redis/序列化固定开销。阈值不是指标名硬编码，换数据/机器可调。</p>
 *
 * <p><b>轻指标无筛选形态预 bypass</b>：{@code sales_order_count} / {@code ticket_count} 的
 * 无 filters 查询（KPI 单行、日趋势、区域×行业热力）实测 query_cost 仅 18–2327；
 * 若每次都先做 fast-path peek + lookup + EXPLAIN 估算，固定开销仍会让热态比无缓存慢。
 * 因此在任何 Redis / 成本估算之前按形态直接 bypass；带 filters 的筛选维度
 * （如 sales_order_count + product + region/industry，cost≈8627）仍走成本准入并能命中缓存。</p>
 *
 * <p>失效：口径版本或 datasetVersion 变化 → 键不同 → 自然不命中旧结果；TTL 到期自动淘汰。</p>
 *
 * <p>击穿保护（single-flight）：未命中后 `SET NX` 抢 rebuild claim，仅抢到的请求回源 DB 并写缓存；
 * 其余等待缓存出现（最多 await-timeout），拿到即返回；等待超时或 Redis 故障时降级为自行执行。
 * 所有 Redis 异常只计数并回源，不阻断查询。</p>
 *
 * <p>空结果哨兵：0 行结果也写缓存，但用更短 TTL（empty-ttl），避免无结果的重复查询反复打 DB。</p>
 */
@Component
public class QueryResultCache {

    private static final Logger log = LoggerFactory.getLogger(QueryResultCache.class);

    static final String KEY_PREFIX = "query:result:v1:";
    private static final String CLAIM_PREFIX = "query:result:claim:";

    private static final RedisScript<Long> RELEASE_CLAIM = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final long ttlSeconds;
    private final long jitterSeconds;
    private final long emptyTtlSeconds;
    private final long awaitTimeoutMs;
    private final long awaitPollMs;
    private final long claimTtlSeconds;
    private final Set<String> enabledMetrics;
    private final String datasetVersion;
    private final double minEstimatedCost;
    private final Set<String> preBypassMetrics;
    private static final double DEFAULT_MIN_ESTIMATED_COST = 5000.0;
    private static final Set<String> DEFAULT_PRE_BYPASS_METRICS = Set.of("sales_order_count", "ticket_count");

    private final Counter hitCounter;
    private final Counter missCounter;
    private final Counter emptyHitCounter;
    private final Counter loadCounter;
    private final Counter waitCounter;
    private final Counter waitHitCounter;
    private final Counter waitTimeoutCounter;
    private final Counter claimCounter;
    private final Counter bypassCounter;
    private final Counter degradeCounter;

    @Autowired
    public QueryResultCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meterRegistry,
                            @Value("${query.cache.enabled:true}") boolean enabled,
                            @Value("${query.cache.ttl-seconds:60}") long ttlSeconds,
                            @Value("${query.cache.jitter-seconds:10}") long jitterSeconds,
                            @Value("${query.cache.empty-ttl-seconds:15}") long emptyTtlSeconds,
                            @Value("${query.cache.await-timeout-ms:3000}") long awaitTimeoutMs,
                            @Value("${query.cache.await-poll-ms:20}") long awaitPollMs,
                            @Value("${query.cache.claim-ttl-seconds:15}") long claimTtlSeconds,
                            @Value("${query.cache.enabled-metrics:sales_order_count,ticket_count,active_contract_amount,ticket_backlog_count}")
                            String enabledMetrics,
                            @Value("${dataset.version:sentinelops_data_v2}") String datasetVersion,
                            @Value("${query.cache.min-estimated-cost:5000}") double minEstimatedCost,
                            @Value("${query.cache.pre-bypass-metrics:sales_order_count,ticket_count}")
                            String preBypassMetrics) {
        this(redis, mapper, meterRegistry, enabled, ttlSeconds, jitterSeconds, emptyTtlSeconds,
                awaitTimeoutMs, awaitPollMs, claimTtlSeconds, parseMetrics(enabledMetrics), datasetVersion,
                minEstimatedCost, parseMetrics(preBypassMetrics));
    }

    /** 单测可用的显式构造。 */
    QueryResultCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meterRegistry,
                     boolean enabled, long ttlSeconds, long jitterSeconds, long emptyTtlSeconds,
                     long awaitTimeoutMs, long awaitPollMs, long claimTtlSeconds,
                     Set<String> enabledMetrics, String datasetVersion) {
        this(redis, mapper, meterRegistry, enabled, ttlSeconds, jitterSeconds, emptyTtlSeconds,
                awaitTimeoutMs, awaitPollMs, claimTtlSeconds, enabledMetrics, datasetVersion,
                DEFAULT_MIN_ESTIMATED_COST);
    }

    /** 单测可显式指定最小估算代价（<=0 表示不按代价过滤）。 */
    QueryResultCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meterRegistry,
                     boolean enabled, long ttlSeconds, long jitterSeconds, long emptyTtlSeconds,
                     long awaitTimeoutMs, long awaitPollMs, long claimTtlSeconds,
                     Set<String> enabledMetrics, String datasetVersion, double minEstimatedCost) {
        this(redis, mapper, meterRegistry, enabled, ttlSeconds, jitterSeconds, emptyTtlSeconds,
                awaitTimeoutMs, awaitPollMs, claimTtlSeconds, enabledMetrics, datasetVersion,
                minEstimatedCost, DEFAULT_PRE_BYPASS_METRICS);
    }

    /** 单测可显式指定轻指标无筛选预 bypass 集合。 */
    QueryResultCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meterRegistry,
                     boolean enabled, long ttlSeconds, long jitterSeconds, long emptyTtlSeconds,
                     long awaitTimeoutMs, long awaitPollMs, long claimTtlSeconds,
                     Set<String> enabledMetrics, String datasetVersion, double minEstimatedCost,
                     Set<String> preBypassMetrics) {
        this.redis = redis;
        this.mapper = mapper;
        this.enabled = enabled;
        this.ttlSeconds = Math.max(1, ttlSeconds);
        this.jitterSeconds = Math.max(0, jitterSeconds);
        this.emptyTtlSeconds = Math.max(1, emptyTtlSeconds);
        this.awaitTimeoutMs = Math.max(1, awaitTimeoutMs);
        this.awaitPollMs = Math.max(1, awaitPollMs);
        this.claimTtlSeconds = Math.max(1, claimTtlSeconds);
        this.enabledMetrics = enabledMetrics == null ? Set.of() : Set.copyOf(enabledMetrics);
        this.datasetVersion = datasetVersion == null ? "" : datasetVersion;
        this.minEstimatedCost = minEstimatedCost;
        this.preBypassMetrics = preBypassMetrics == null ? Set.of() : Set.copyOf(preBypassMetrics);
        this.hitCounter = counter(meterRegistry, "query.result_cache.hit", "result cache hits (incl. empty sentinel)");
        this.missCounter = counter(meterRegistry, "query.result_cache.miss", "result cache misses");
        this.emptyHitCounter = counter(meterRegistry, "query.result_cache.empty_hit", "empty-result sentinel hits");
        this.loadCounter = counter(meterRegistry, "query.result_cache.load", "result cache miss -> DB load");
        this.waitCounter = counter(meterRegistry, "query.result_cache.wait", "requests waiting for cache rebuild");
        this.waitHitCounter = counter(meterRegistry, "query.result_cache.wait_hit", "waiters served by rebuilt cache");
        this.waitTimeoutCounter = counter(meterRegistry, "query.result_cache.wait_timeout", "waiters timed out -> DB load");
        this.claimCounter = counter(meterRegistry, "query.result_cache.claim", "rebuild claims acquired");
        this.bypassCounter = counter(meterRegistry, "query.result_cache.bypass", "queries bypassing result cache");
        this.degradeCounter = counter(meterRegistry, "query.result_cache.degrade", "result cache Redis failures -> DB");
    }

    private static Set<String> parseMetrics(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    private static Counter counter(MeterRegistry registry, String name, String description) {
        return registry == null ? null : Counter.builder(name).description(description).register(registry);
    }

    private static void inc(Counter counter) {
        if (counter != null) {
            counter.increment();
        }
    }

    /** 缓存条目：rows 即查询结果；empty=true 表示空结果哨兵。 */
    public record CachedResult(List<Map<String, Object>> rows, boolean empty) {
    }

    /** 回源占位结果：acquired=true 表示可以执行 DB；token=null 表示 Redis 故障降级放行（无需释放）。 */
    public record Claim(boolean acquired, String token) {
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 只对「平台级作用域 + 实测高频指标白名单」启用共享结果缓存。
     * 带行级数据范围的角色（客户经理 / 企业管理员等）返回 false → bypass。
     */
    public boolean isEligible(String scopeRole, String metricName) {
        if (!enabled || metricName == null || !enabledMetrics.contains(metricName)) {
            return false;
        }
        return Roles.OPS_ADMIN.equals(scopeRole) || Roles.SERVICE_AGENT.equals(scopeRole);
    }

    /**
     * 命中/回源前的第二道准入：只有预计 query_cost 达到阈值才值得共享缓存。
     * 便宜查询（单行 KPI、日趋势）回源反而比 Redis+序列化快，直接 bypass。
     */
    public boolean isCostWorthy(long estimatedRows, double estimatedQueryCost) {
        if (!enabled) {
            return false;
        }
        return minEstimatedCost <= 0 || estimatedQueryCost >= minEstimatedCost;
    }

    /**
     * 轻指标（默认 sales_order_count / ticket_count）的无筛选查询在最前面短路：
     * 不解析指标版本、不算 key、不 GET Redis、不做 EXPLAIN 估算，直接 bypass。
     * 带 filters 的查询不在此列（筛选维度可缓存）；其它指标由 EXPLAIN 成本准入决定。
     */
    public boolean isPreBypassed(QueryRequest request) {
        if (!enabled || request == null || request.metricId() == null) {
            return false;
        }
        if (!preBypassMetrics.contains(request.metricId())) {
            return false;
        }
        return request.filters() == null || request.filters().isEmpty();
    }

    /** 生成结果缓存键；只含查询语义与版本，不含 user / tenant。 */
    public String key(String metricName, int metricVersion, QueryRequest request) {
        // groupBy 顺序影响输出列顺序 → 保持原顺序；filters 是 AND 条件 → 排序后规范化。
        String groupBy = request.groupBy() == null ? "" : String.join(",", request.groupBy());
        String filters = request.filters() == null ? "" : request.filters().stream()
                .map(filter -> filter.field() + "|"
                        + (filter.op() == null ? "" : filter.op().toUpperCase(Locale.ROOT)) + "|"
                        + filter.value())
                .sorted().collect(Collectors.joining(";"));
        String timeRange = request.timeRange() == null ? ""
                : request.timeRange().start() + ".." + request.timeRange().end();
        String canonical = String.join("\u001f",
                "qres-v1",
                datasetVersion,
                metricName == null ? "" : metricName,
                Integer.toString(metricVersion),
                groupBy,
                filters,
                timeRange,
                "limit=" + request.limit());
        return KEY_PREFIX + sha256(canonical).substring(0, 32);
    }

    /**
     * 读缓存：命中（含空哨兵）计 hit；未命中计 miss；Redis 异常计 degrade 并当作未命中回源。
     * 不抛异常——缓存是加速层，可用性优先。
     */
    public Optional<CachedResult> lookup(String key) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null) {
                inc(missCounter);
                return Optional.empty();
            }
            CachedResult value = mapper.readValue(json, CachedResult.class);
            inc(hitCounter);
            if (value.rows() != null && value.rows().isEmpty()) {
                inc(emptyHitCounter);
            }
            return Optional.of(value);
        } catch (Exception exception) {
            inc(degradeCounter);
            log.warn("query result cache read degraded, key={}", key, exception);
            return Optional.empty();
        }
    }

    /**
     * 无计数探针（M5 缓存命中快速路径用）：只读一次缓存判断是否命中，不改变 hit/miss/degrade 计数、
     * 不抛异常。真正命中由调用方在完成身份/意图/限流/幂等校验后调 {@link #recordHit(boolean)} 记账；
     * 未命中则交回隔离池路径，由 {@link #lookup(String)} 正常计 miss。
     */
    public Optional<CachedResult> peek(String key) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null) {
                return Optional.empty();
            }
            return Optional.of(mapper.readValue(json, CachedResult.class));
        } catch (Exception exception) {
            // 降级计数留给后续 lookup/execute 正常路径记录，避免一次请求重复计数。
            return Optional.empty();
        }
    }

    /** 快速路径确认命中后补记 hit（与 lookup 的 hit/empty_hit 口径一致）。 */
    public void recordHit(boolean empty) {
        inc(hitCounter);
        if (empty) {
            inc(emptyHitCounter);
        }
    }

    /**
     * 抢冷缓存重建权：SET NX + 唯一 token（释放时 Lua compare&delete，不会误删别人的占位）。
     * Redis 故障时降级为 acquired=true、token=null（继续回源 DB，不阻塞、不释放）。
     */
    public Claim tryClaim(String key) {
        try {
            String token = UUID.randomUUID().toString();
            Boolean ok = redis.opsForValue()
                    .setIfAbsent(CLAIM_PREFIX + key, token, Duration.ofSeconds(claimTtlSeconds));
            if (Boolean.TRUE.equals(ok)) {
                inc(claimCounter);
                return new Claim(true, token);
            }
            return new Claim(false, null);
        } catch (Exception exception) {
            inc(degradeCounter);
            log.warn("query result cache claim degraded, key={}", key, exception);
            return new Claim(true, null);
        }
    }

    /**
     * 等待其他请求重建缓存：轮询缓存直到出现、超时或 Redis 故障。
     * 超时/故障返回 empty，调用方降级为自行回源 DB。
     */
    public Optional<CachedResult> awaitValue(String key) {
        inc(waitCounter);
        long deadline = System.currentTimeMillis() + awaitTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                String json = redis.opsForValue().get(key);
                if (json != null) {
                    CachedResult value = mapper.readValue(json, CachedResult.class);
                    inc(hitCounter);
                    if (value.rows() != null && value.rows().isEmpty()) {
                        inc(emptyHitCounter);
                    }
                    inc(waitHitCounter);
                    return Optional.of(value);
                }
            } catch (Exception exception) {
                inc(degradeCounter);
                log.warn("query result cache await degraded, key={}", key, exception);
                return Optional.empty();
            }
            try {
                Thread.sleep(awaitPollMs);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
        inc(waitTimeoutCounter);
        return Optional.empty();
    }

    /** 回源 DB（用于观测「未命中 → 真实执行」的次数）。 */
    public void recordLoad() {
        inc(loadCounter);
    }

    /** 查询不符合缓存条件（非平台作用域 / 指标不在高频白名单 / 缓存关闭）。 */
    public void recordBypass() {
        inc(bypassCounter);
    }

    /**
     * 写缓存：TTL = 基础 TTL + [0, jitter] 秒随机抖动；空结果用更短的 empty TTL。
     * 写失败只计数，不阻断查询返回。
     */
    public void put(String key, List<Map<String, Object>> rows) {
        try {
            List<Map<String, Object>> safeRows = rows == null ? List.of() : rows;
            boolean empty = safeRows.isEmpty();
            long ttl = empty ? emptyTtlSeconds : ttlSeconds + ThreadLocalRandom.current().nextInt((int) jitterSeconds + 1);
            String json = mapper.writeValueAsString(new CachedResult(safeRows, empty));
            redis.opsForValue().set(key, json, Duration.ofSeconds(Math.max(1, ttl)));
        } catch (Exception exception) {
            inc(degradeCounter);
            log.warn("query result cache put skipped, key={}", key, exception);
        }
    }

    /** 释放重建占位：只有持有同一 token 的请求能删除（Lua compare&delete）。 */
    public void releaseClaim(String key, String token) {
        if (token == null) {
            return;
        }
        try {
            redis.execute(RELEASE_CLAIM, List.of(CLAIM_PREFIX + key), token);
        } catch (Exception exception) {
            // 删除失败靠 claim TTL 兜底，不阻断主链路。
            log.warn("query result cache claim release skipped, key={}", key, exception);
        }
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}

package com.enterpriseops.platform.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.entity.MetricDefinition;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 指标定义缓存（Cache-Aside）。
 *
 * <p>指标定义是网关的口径信任根，每次查询都要读取，读多写少，适合缓存。
 * 设计取舍见 docs/project/ARCHITECTURE.md：
 * <ul>
 *   <li>读失败降级回源 DB——缓存是加速层，不是依赖层；</li>
 *   <li>不存在的指标写空值哨兵 + 短 TTL，防缓存穿透；</li>
 *   <li>TTL 加随机抖动，防缓存雪崩；</li>
 *   <li>写操作由调用方在 DB 成功后调用 {@link #evict(String)}，写后删缓存；</li>
 *   <li>缓存精简口径快照，不缓存实体时间戳，避开 LocalDateTime 序列化歧义。</li>
 * </ul>
 */
@Component
public class MetricDefinitionCache {

    static final Duration TTL = Duration.ofMinutes(10);
    static final Duration NEGATIVE_TTL = Duration.ofSeconds(30);
    private static final String NEGATIVE = "{\"negative\":true}";
    private static final String PREFIX = "metric:def:";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final Counter hits;
    private final Counter misses;
    private final Counter degradations;

    public MetricDefinitionCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry registry) {
        this.redis = redis;
        this.mapper = mapper;
        this.hits = Counter.builder("metric.cache.hit").register(registry);
        this.misses = Counter.builder("metric.cache.miss").register(registry);
        this.degradations = Counter.builder("metric.cache.degrade").register(registry);
    }

    /**
     * @param hit      是否命中缓存
     * @param negative 命中项是否为空值哨兵（指标不存在）
     * @param metric   还原后的指标定义；仅 hit && !negative 时非空
     */
    public record Lookup(boolean hit, boolean negative, MetricDefinition metric) {
    }

    public Lookup lookup(String metricName) {
        try {
            String json = redis.opsForValue().get(PREFIX + metricName);
            if (json == null) {
                misses.increment();
                return new Lookup(false, false, null);
            }
            hits.increment();
            if (NEGATIVE.equals(json)) {
                return new Lookup(true, true, null);
            }
            return new Lookup(true, false, mapper.readValue(json, CachedMetric.class).toEntity());
        } catch (Exception ignored) {
            // 缓存是加速层：读失败当作未命中，由调用方回源 DB，不影响查询可用性。
            degradations.increment();
            return new Lookup(false, false, null);
        }
    }

    public void put(MetricDefinition metric) {
        try {
            String json = mapper.writeValueAsString(CachedMetric.from(metric));
            long jitter = ThreadLocalRandom.current().nextInt(0, 61);
            redis.opsForValue().set(PREFIX + metric.getMetricName(), json, TTL.plusSeconds(jitter));
        } catch (Exception ignored) {
            degradations.increment();
        }
    }

    public void putNegative(String metricName) {
        try {
            redis.opsForValue().set(PREFIX + metricName, NEGATIVE, NEGATIVE_TTL);
        } catch (Exception ignored) {
            degradations.increment();
        }
    }

    /** 写后删缓存：删除天然幂等，避免双写把旧口径写回缓存。 */
    public void evict(String metricName) {
        try {
            redis.delete(PREFIX + metricName);
        } catch (Exception ignored) {
            degradations.increment();
        }
    }

    /** 口径快照：只缓存编译所需字段，避免序列化实体的 LocalDateTime。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CachedMetric(Long id, String domain, String metricName, String businessDefinition,
                               String grain, String timeDimension, String sqlTemplate,
                               String allowedDimensions, String allowedFilters,
                               String owner, Integer version, String status) {

        static CachedMetric from(MetricDefinition metric) {
            return new CachedMetric(metric.getId(), metric.getDomain(), metric.getMetricName(),
                    metric.getBusinessDefinition(), metric.getGrain(), metric.getTimeDimension(),
                    metric.getSqlTemplate(), metric.getAllowedDimensions(), metric.getAllowedFilters(),
                    metric.getOwner(), metric.getVersion(), metric.getStatus());
        }

        MetricDefinition toEntity() {
            MetricDefinition metric = new MetricDefinition();
            metric.setId(id);
            metric.setDomain(domain);
            metric.setMetricName(metricName);
            metric.setBusinessDefinition(businessDefinition);
            metric.setGrain(grain);
            metric.setTimeDimension(timeDimension);
            metric.setSqlTemplate(sqlTemplate);
            metric.setAllowedDimensions(allowedDimensions);
            metric.setAllowedFilters(allowedFilters);
            metric.setOwner(owner);
            metric.setVersion(version);
            metric.setStatus(status);
            return metric;
        }
    }
}

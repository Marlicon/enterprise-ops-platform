package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.common.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 执行前用 EXPLAIN 估算成本，双维度判定：
 *
 * <ul>
 *   <li>{@code rows}：扫描行数；</li>
 *   <li>{@code query_cost}：优化器综合代价（FORMAT=JSON 才给出）。</li>
 * </ul>
 *
 * <p>为什么两个都要：实测全表 GROUP BY status 的 EXPLAIN rows 只估 11047，
 * 低于 10 万阈值而放行，实际单查 p50 7.7s、500 并发 92% 客户端超时；
 * 同一查询的 query_cost 是 10113，能反映"这不是便宜查询"。</p>
 *
 * <p><b>只取顶层 cost_info.query_cost，不递归累加</b>：MySQL 的 JSON EXPLAIN 中，
 * 嵌套 query_block 的 query_cost 是包含关系（父级已含子级），全部累加会重复计算，
 * 造成错误拒绝。顶层值已是整个查询的估算成本。</p>
 *
 * <p><b>短期缓存</b>：同一 SQL digest + 参数指纹在短 TTL 内复用 EXPLAIN 结果，
 * 避免高并发下 EXPLAIN 本身成为瓶颈；TTL 到期后重新估算，避免统计信息变化后
 * 永久沿用旧阈值判断。缓存只影响判定速度，不改变放行/拒绝语义。</p>
 */
@Component
public class QueryCostGate {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private volatile long maxScanRows;
    private volatile double maxQueryCost;
    private final Duration cacheTtl;
    private final Map<String, CachedEstimate> cache = new ConcurrentHashMap<>();
    private final Counter allowCounter;
    private final Counter rejectCounter;
    private final Counter cacheHitCounter;

    @Autowired
    public QueryCostGate(NamedParameterJdbcTemplate jdbcTemplate,
                         @Value("${query.cost.max-scan-rows:400000}") long maxScanRows,
                         @Value("${query.cost.max-query-cost:120000}") double maxQueryCost,
                         @Value("${query.cost.explain-cache-ttl-seconds:10}") long cacheTtlSeconds,
                         MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.maxScanRows = maxScanRows;
        this.maxQueryCost = maxQueryCost;
        this.cacheTtl = Duration.ofSeconds(Math.max(0, cacheTtlSeconds));
        this.allowCounter = counter(meterRegistry, "query.cost.gate.allow", "queries admitted by cost gate");
        this.rejectCounter = counter(meterRegistry, "query.cost.gate.reject", "queries rejected by cost gate");
        this.cacheHitCounter = counter(meterRegistry, "query.cost.explain.cache.hit", "EXPLAIN result cache hits");
    }

    /** 兼容旧单测：不传 query_cost 阈值时禁用该维度，只按 rows 判定。 */
    public QueryCostGate(NamedParameterJdbcTemplate jdbcTemplate, long maxScanRows) {
        this(jdbcTemplate, maxScanRows, Double.MAX_VALUE, 0, null);
    }

    /** 兼容旧单测：双阈值构造，关闭缓存且无指标依赖。 */
    public QueryCostGate(NamedParameterJdbcTemplate jdbcTemplate, long maxScanRows, double maxQueryCost) {
        this(jdbcTemplate, maxScanRows, maxQueryCost, 0, null);
    }

    private static Counter counter(MeterRegistry registry, String name, String description) {
        return registry == null ? null : Counter.builder(name).description(description).register(registry);
    }

    /** 动态生效：由配置变更监听调用；传 null 表示该项保持当前值。 */
    public void setThresholds(Long scanRows, Double queryCost) {
        if (scanRows != null && scanRows > 0) {
            this.maxScanRows = scanRows;
        }
        if (queryCost != null && queryCost > 0) {
            this.maxQueryCost = queryCost;
        }
        // 阈值变化后立即失效缓存，避免旧阈值口径残留。
        cache.clear();
    }

    /** 估算结果（rows / MySQL 顶层 query_cost），供成本准入与结果缓存按代价分层共用。 */
    public record Estimate(long rows, double cost) { }

    public long check(String securedSql, MapSqlParameterSource parameters) {
        return checkWithEstimate(securedSql, parameters).rows();
    }

    /**
     * 与 {@link #check} 同语义（超限仍抛 {@code COST_GATE_REJECTED}），同时返回估算值，
     * 让结果缓存按 query_cost 判断是否值得缓存；不改变原 check 的调用方与计数口径。
     */
    public Estimate checkWithEstimate(String securedSql, MapSqlParameterSource parameters) {
        String digest = digest(securedSql, parameters);
        CachedEstimate cached = !cacheTtl.isZero() ? cache.get(digest) : null;
        long estimatedRows;
        double queryCost;
        if (cached != null && cached.isFresh(cacheTtl)) {
            estimatedRows = cached.rows();
            queryCost = cached.cost();
            if (cacheHitCounter != null) {
                cacheHitCounter.increment();
            }
        } else {
            Estimate fresh = explain(securedSql, parameters);
            estimatedRows = fresh.rows();
            queryCost = fresh.cost();
            if (!cacheTtl.isZero()) {
                cache.put(digest, new CachedEstimate(estimatedRows, queryCost, Instant.now()));
            }
        }

        if (estimatedRows > maxScanRows) {
            reject(estimatedRows, "estimated scan rows exceed configured limit: " + estimatedRows);
        }
        if (queryCost > maxQueryCost) {
            reject(estimatedRows, "estimated query cost exceed configured limit: " + queryCost);
        }
        if (allowCounter != null) {
            allowCounter.increment();
        }
        return new Estimate(estimatedRows, queryCost);
    }

    private void reject(long rows, String reason) {
        if (rejectCounter != null) {
            rejectCounter.increment();
        }
        throw new GatewayException(ErrorCode.COST_GATE_REJECTED, reason);
    }

    private Estimate explain(String securedSql, MapSqlParameterSource parameters) {
        List<Map<String, Object>> explainRows = jdbcTemplate.queryForList(
                "EXPLAIN FORMAT=JSON " + securedSql, parameters);
        long estimatedRows = 0;
        double queryCost = 0;

        for (Map<String, Object> row : explainRows) {
            Object json = row.get("EXPLAIN");
            if (json != null) {
                try {
                    JsonNode root = objectMapper.readTree(json.toString());
                    JsonNode costInfo = root.path("query_block").path("cost_info");
                    JsonNode cost = costInfo.path("query_cost");
                    if (cost.isTextual()) {
                        queryCost = Double.parseDouble(cost.asText());
                    } else if (cost.isNumber()) {
                        queryCost = cost.asDouble();
                    }
                    estimatedRows = sumTopLevelRows(root);
                    continue;
                } catch (Exception ignored) {
                    // JSON 解析失败退化到下面的 rows 汇总。
                }
            }
            Object rows = row.get("rows");
            if (rows instanceof Number number) {
                estimatedRows += number.longValue();
            }
        }
        return new Estimate(estimatedRows, queryCost);
    }

    /** digest 同时包含 SQL 与参数值：同 SQL 不同时间窗不能共用 EXPLAIN 判定。 */
    private String digest(String sql, MapSqlParameterSource parameters) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String raw = sql + "|" + (parameters == null ? "" : parameters.getValues());
            return hex(md.digest(raw.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (Exception exception) {
            return Integer.toHexString(sql.hashCode());
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x", value));
        }
        return builder.toString();
    }

    /**
     * 只累加顶层 query_block 下的 rows_produced_per_join。
     * 不递归：嵌套节点的 rows 是中间结果，累加会夸大。
     */
    private long sumTopLevelRows(JsonNode root) {
        long total = 0;
        JsonNode queryBlock = root.path("query_block");
        if (queryBlock.isMissingNode()) {
            return 0;
        }
        total += firstNumber(queryBlock, "rows_produced_per_join");
        for (String wrapper : new String[]{"grouping_operation", "ordering_operation", "distinct"}) {
            JsonNode op = queryBlock.path(wrapper);
            if (!op.isMissingNode()) {
                total += firstNumber(op, "rows_produced_per_join");
                JsonNode table = op.path("table");
                if (!table.isMissingNode()) {
                    total += firstNumber(table, "rows_produced_per_join");
                }
            }
        }
        return total;
    }

    private long firstNumber(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asLong() : 0;
    }

    private record CachedEstimate(long rows, double cost, Instant at) {
        boolean isFresh(Duration ttl) {
            return Duration.between(at, Instant.now()).compareTo(ttl) <= 0;
        }
    }
}

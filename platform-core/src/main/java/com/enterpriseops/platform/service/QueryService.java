package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.AuditEvent;
import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.parser.SqlPolicyValidator;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.security.FieldMasker;
import com.enterpriseops.platform.security.RowLevelPolicyInjector;
import com.enterpriseops.platform.security.TenantContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import com.enterpriseops.platform.common.ErrorCode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class QueryService {

    private final MetricService metricService;
    private final MetricCompiler metricCompiler;
    private final RowLevelPolicyInjector policyInjector;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final QuerySnapshotStore snapshotStore;
    private final QueryCostGate costGate;
    private final QueryRateLimiter rateLimiter;
    private final AuditService auditService;
    private final SqlPolicyValidator sqlPolicyValidator;
    private final EquivalenceChecker equivalenceChecker;
    private final String tenantColumn;
    private final FieldMasker fieldMasker;
    private final QueryStageTimers timers;
    private final RequestCanonicalizer canonicalizer;
    private final QueryResultCache resultCache;

    // Spring 用完整构造函数；兼容构造函数保留给既有单测直接创建服务。
    @Autowired
    public QueryService(MetricService metricService,
                        MetricCompiler metricCompiler,
                        RowLevelPolicyInjector policyInjector,
                        NamedParameterJdbcTemplate jdbcTemplate,
                        QuerySnapshotStore snapshotStore,
                        QueryCostGate costGate,
                        QueryRateLimiter rateLimiter,
                        AuditService auditService,
                        SqlPolicyValidator sqlPolicyValidator,
                        EquivalenceChecker equivalenceChecker,
                        FieldMasker fieldMasker,
                        QueryStageTimers timers,
                        RequestCanonicalizer canonicalizer,
                        QueryResultCache resultCache,
                        @Value("${query.security.tenant-column:tenant_id}") String tenantColumn) {
        this.metricService = metricService;
        this.metricCompiler = metricCompiler;
        this.policyInjector = policyInjector;
        this.jdbcTemplate = jdbcTemplate;
        this.snapshotStore = snapshotStore;
        this.costGate = costGate;
        this.rateLimiter = rateLimiter;
        this.auditService = auditService;
        this.sqlPolicyValidator = sqlPolicyValidator;
        this.equivalenceChecker = equivalenceChecker;
        this.fieldMasker = fieldMasker;
        this.timers = timers;
        this.canonicalizer = canonicalizer;
        this.resultCache = resultCache;
        this.tenantColumn = tenantColumn;
    }

    /** 兼容旧单测 / 兼容构造：不启用结果缓存（resultCache = null）。 */
    public QueryService(MetricService metricService,
                        MetricCompiler metricCompiler,
                        RowLevelPolicyInjector policyInjector,
                        NamedParameterJdbcTemplate jdbcTemplate,
                        QuerySnapshotStore snapshotStore,
                        QueryCostGate costGate,
                        QueryRateLimiter rateLimiter,
                        AuditService auditService,
                        SqlPolicyValidator sqlPolicyValidator,
                        EquivalenceChecker equivalenceChecker,
                        FieldMasker fieldMasker,
                        QueryStageTimers timers,
                        RequestCanonicalizer canonicalizer,
                        String tenantColumn) {
        this(metricService, metricCompiler, policyInjector, jdbcTemplate, snapshotStore, costGate,
                rateLimiter, auditService, sqlPolicyValidator, equivalenceChecker, fieldMasker, timers,
                canonicalizer, null, tenantColumn);
    }

    public QueryService(MetricService metricService,
                        MetricCompiler metricCompiler,
                        RowLevelPolicyInjector policyInjector,
                        NamedParameterJdbcTemplate jdbcTemplate,
                        QuerySnapshotStore snapshotStore,
                        QueryCostGate costGate,
                        QueryRateLimiter rateLimiter,
                        AuditService auditService,
                        SqlPolicyValidator sqlPolicyValidator,
                        EquivalenceChecker equivalenceChecker,
                        String tenantColumn) {
        this(metricService, metricCompiler, policyInjector, jdbcTemplate, snapshotStore, costGate,
                rateLimiter, auditService, sqlPolicyValidator, equivalenceChecker,
                new FieldMasker(), QueryStageTimers.forTest(), null, tenantColumn);
    }

    public QueryResult execute(QueryRequest request, TenantContext tenantContext) {
        Instant startedAt = Instant.now();
        String securedSql = null;
        Long metricId = null;
        long estimatedRows = 0;
        String claimScope = null;
        boolean claimed = false;
        String resultCacheKey = null;
        QueryResultCache.Claim resultCacheClaim = null;
        try {
        String scopeKey = snapshotScope(tenantContext);
        // 幂等 key 纳入请求参数指纹：同一 requestId 换参数必须视为不同请求，
        // 否则会命中上一次的快照返回错误结果。兼容构造下 canonicalizer 为 null，行为不变。
        String fingerprint = canonicalizer == null
                ? null : canonicalizer.fingerprint(request, scopeKey);
        String idempotencyScope = fingerprint == null
                ? scopeKey : scopeKey + ":" + fingerprint;
        // 先限流；再把 requestId 绑定到参数指纹，同一 ID 换参数直接判幂等冲突。
        // 兼容构造（canonicalizer 为 null）跳过绑定，保持既有行为。
        timers.recordRunnable("rate_limit", () -> rateLimiter.check(scopeKey));
        if (fingerprint != null) {
            final String boundFingerprint = fingerprint;
            boolean consistent = timers.record("idempotency_bind",
                    () -> snapshotStore.bindRequestFingerprint(scopeKey, request.requestId(), boundFingerprint));
            if (!consistent) {
                throw new GatewayException(ErrorCode.IDEMPOTENCY_CONFLICT,
                        "requestId was already used with different parameters");
            }
        }
        var cached = timers.record("snapshot_read",
                () -> snapshotStore.get(idempotencyScope, request.requestId()));
        if (cached.isPresent()) {
            return cached.get();
        }
        // 原子占位：并发下只有一个请求执行真实 SQL，其余等待快照，避免全部穿透。
        // 用抢占标志区分"我负责执行"和"我等待结果"，finally 里只由执行方释放。
        claimed = timers.record("snapshot_claim",
                () -> snapshotStore.tryClaim(idempotencyScope, request.requestId()));
        claimScope = idempotencyScope;
        if (!claimed) {
            var awaited = timers.record("snapshot_await",
                    () -> snapshotStore.awaitSnapshot(idempotencyScope, request.requestId()));
            if (awaited.isPresent()) {
                return awaited.get();
            }
            // 等待超时：持锁方可能失败/超时，降级为自行执行，不被卡住。
        }
        QueryRequest.TimeRange timeRange = request.timeRange();
        if (timeRange == null || timeRange.start().isAfter(timeRange.end())) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "a valid timeRange is required");
        }

        var metric = timers.record("metric_resolve",
                () -> metricService.getEnabled(request.metricId()));
        metricId = metric.getId();
        List<MetricCompiler.Filter> filters = request.filters().stream()
                .map(filter -> new MetricCompiler.Filter(filter.field(), filter.op(), filter.value()))
                .toList();
        Map<String, String> filterValues = request.filters().stream()
                .collect(LinkedHashMap::new,
                        (values, filter) -> values.put(filter.field(), filter.value()),
                        Map::putAll);
        var compiled = timers.record("compile", () ->
                metricCompiler.compile(metric, request.groupBy(), filters,
                        timeRange.start(), timeRange.end(), request.limit()));
        boolean equivalenceVerified = request.candidateSql() == null || request.candidateSql().isBlank();
        if (!equivalenceVerified) {
            final String compiledSql = compiled.sql();
            equivalenceVerified = timers.record("equivalence", () -> {
                var candidate = sqlPolicyValidator.validate(request.candidateSql(),
                        sqlPolicyValidator.extractTables(compiledSql), java.util.Set.of());
                // 候选 SQL 只用于证明调用方意图，真正执行的仍是指标基准 SQL。
                return equivalenceChecker.isEquivalent(compiledSql, candidate);
            });
        }

        // 先把租户条件加入 SQL，再执行数据库查询，避免把权限控制留给调用方。
        final String finalSql = timers.record("policy_inject",
                () -> policyInjector.inject(compiled.sql(), tenantColumn, tenantContext));
        securedSql = finalSql;
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("start", timeRange.start())
                .addValue("end", timeRange.end());
        filterValues.forEach(parameters::addValue);

        // M4 结果缓存：只在身份 / 指标 / 编译 / 等价 / 行级策略全部校验通过之后才允许命中。
        // 共享缓存只对平台级作用域（OPS_ADMIN / SERVICE_AGENT，无租户谓词）开放；
        // 客户经理、企业管理员等带数据范围的角色 bypass，避免跨作用域误命中。
        // 2026-12-22 成本准入优化：miss 后先用成本闸门的估算判断是否值得缓存；
        // 便宜查询（KPI 单行/日趋势）不 claim、不写缓存，避免 Redis 固定开销反超 SQL。
        boolean costEstimated = false;
        if (resultCache != null) {
            // 轻指标无筛选形态（KPI 单行/日趋势/热力）在任何 Redis/成本估算前提前 bypass，
            // 避免“fast-path peek + lookup + EXPLAIN”固定开销让热态比无缓存更慢；
            // 带 filters 的筛选维度与其它重查询仍走成本准入/缓存。
            boolean cacheEligible = resultCache.isEligible(tenantContext.scopeRole(), request.metricId())
                    && !resultCache.isPreBypassed(request);
            if (!cacheEligible) {
                resultCache.recordBypass();
            } else {
                resultCacheKey = resultCache.key(request.metricId(), metric.getVersion(), request);
                final String cacheKeyForLookup = resultCacheKey;
                Optional<QueryResultCache.CachedResult> cachedResult = timers.record("result_cache_get",
                        () -> resultCache.lookup(cacheKeyForLookup));
                if (cachedResult.isPresent()) {
                    return finishFromResultCache(request, tenantContext, metric, finalSql,
                            cachedResult.get(), startedAt, idempotencyScope, equivalenceVerified);
                }
                // 未命中：先做一次成本估算（EXPLAIN 有短 TTL 缓存），再按代价决定是否进入单飞/写缓存。
                final QueryCostGate.Estimate[] estimate = new QueryCostGate.Estimate[1];
                timers.recordRunnable("cost_gate",
                        () -> estimate[0] = costGate.checkWithEstimate(finalSql, parameters));
                estimatedRows = estimate[0].rows();
                costEstimated = true;
                if (resultCache.isCostWorthy(estimate[0].rows(), estimate[0].cost())) {
                    resultCacheClaim = timers.record("result_cache_claim",
                            () -> resultCache.tryClaim(cacheKeyForLookup));
                    if (!resultCacheClaim.acquired()) {
                        Optional<QueryResultCache.CachedResult> awaitedResult = timers.record("result_cache_await",
                                () -> resultCache.awaitValue(cacheKeyForLookup));
                        if (awaitedResult.isPresent()) {
                            return finishFromResultCache(request, tenantContext, metric, finalSql,
                                    awaitedResult.get(), startedAt, idempotencyScope, equivalenceVerified);
                        }
                        // 等待超时 / Redis 降级：自行回源 DB，不被卡死。
                    }
                    resultCache.recordLoad();
                } else {
                    // 便宜查询：不计 load/claim，不写缓存；直接走后续真实执行。
                    resultCache.recordBypass();
                    resultCacheKey = null;
                }
            }
        }

        // EXPLAIN 只做估算，不读取业务结果；超过阈值时不会调用真正的查询。
        // 缓存候选已在 lookup miss 后估算过；其余（非平台角色/非白名单/缓存关闭）仍在此处校验。
        if (!costEstimated) {
            final long[] rowsEstimate = new long[1];
            timers.recordRunnable("cost_gate", () -> rowsEstimate[0] = costGate.check(finalSql, parameters));
            estimatedRows = rowsEstimate[0];
        }
        final long finalEstimatedRows = estimatedRows;

        // 真实执行：queryTimeout 由 JdbcTemplate 全局配置（5s），
        // 成本闸门漏过时这里是最后一道硬兜底。
        List<Map<String, Object>> rows = timers.record("execute",
                () -> jdbcTemplate.queryForList(finalSql, parameters)
                        .stream().map(this::maskSensitiveFields).toList());
        QueryResult result = new QueryResult(request.requestId(), java.util.UUID.randomUUID().toString(),
                metric.getVersion(), rows, java.time.Duration.between(startedAt, Instant.now()).toMillis(),
                equivalenceVerified);
        if (resultCacheKey != null) {
            final String cacheKeyForPut = resultCacheKey;
            final List<Map<String, Object>> rowsForCache = rows;
            timers.recordRunnable("result_cache_put", () -> resultCache.put(cacheKeyForPut, rowsForCache));
        }
        timers.recordRunnable("snapshot_write", () -> snapshotStore.putIfAbsent(idempotencyScope, result));
        timers.recordRunnable("audit_write", () -> auditService.record(new AuditEvent(
                request.requestId(), tenantContext.tenantId(), tenantContext.auditCaller(), metric.getId(),
                finalSql, request.candidateSql(), "PASS", null, finalEstimatedRows,
                result.costMs(), result.snapshotId())));
        return result;
        } catch (QueryTimeoutException exception) {
            recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows,
                    startedAt, "TIMEOUT", exception.getMessage());
            throw new GatewayException(ErrorCode.QUERY_TIMEOUT,
                    "query execution timed out; narrow the time range or add filters");
        } catch (GatewayException exception) {
            recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows, startedAt, exception);
            throw exception;
        } catch (RuntimeException exception) {
            recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows, startedAt, exception);
            throw exception;
        } finally {
            // 只有抢到占位的请求负责释放；失败/超时也释放，避免等待者空等到超时。
            if (claimed && claimScope != null) {
                snapshotStore.releaseClaim(claimScope, request.requestId());
            }
            if (resultCacheClaim != null && resultCacheClaim.acquired()) {
                resultCache.releaseClaim(resultCacheKey, resultCacheClaim.token());
            }
        }

    }

    /**
     * 命中结果缓存后的收尾：按当前 requestId 生成新的 QueryResult，写幂等快照并记审计（PASS）。
     * 不查指标定义、不跑 EXPLAIN / 成本闸门、不执行 SQL；身份与意图校验已在命中前完成。
     */
    private QueryResult finishFromResultCache(QueryRequest request, TenantContext tenantContext,
                                              MetricDefinition metric, String finalSql,
                                              QueryResultCache.CachedResult cached, Instant startedAt,
                                              String idempotencyScope, boolean equivalenceVerified) {
        List<Map<String, Object>> rows = cached.rows() == null ? List.of() : cached.rows();
        QueryResult result = new QueryResult(request.requestId(), java.util.UUID.randomUUID().toString(),
                metric.getVersion(), rows,
                java.time.Duration.between(startedAt, Instant.now()).toMillis(), equivalenceVerified);
        timers.recordRunnable("snapshot_write", () -> snapshotStore.putIfAbsent(idempotencyScope, result));
        timers.recordRunnable("audit_write", () -> auditService.record(new AuditEvent(
                request.requestId(), tenantContext.tenantId(), tenantContext.auditCaller(), metric.getId(),
                finalSql, request.candidateSql(), "PASS", null, 0, result.costMs(), result.snapshotId())));
        return result;
    }

    /**
     * M5 结果缓存命中快速路径：**不进入查询隔离线程池 / 不占舱壁与队列**，在 Web 线程完成校验并直接返回。
     *
     * <p>只处理「平台作用域 + 高频指标白名单 + candidateSql 为空 + 结果缓存命中」的情况；其余一律返回
     * {@code Optional.empty()}，交回 {@link QueryExecutionGateway} 的隔离池路径（{@link #execute}），
     * 原错误处理、审计与告警语义不变。</p>
     *
     * <p>顺序：可缓存性 → timeRange → 指标解析 → 无计数 peek 缓存 → 命中后才编译/白名单/行级策略校验 →
     * 限流 → requestId 幂等绑定 → 快照读取 → 记 hit → 写快照/审计。未命中时只多做一次指标解析（Redis 口径缓存），
     * 不消费限流、不绑幂等、不改变 hit/miss 计数。</p>
     */
    public Optional<QueryResult> tryServeCacheHit(QueryRequest request, TenantContext tenantContext) {
        if (resultCache == null || !resultCache.isEligible(tenantContext.scopeRole(), request.metricId())
                || resultCache.isPreBypassed(request)) {
            return Optional.empty();
        }
        if (request.candidateSql() != null && !request.candidateSql().isBlank()) {
            // 候选 SQL 等价校验与失败审计走原隔离路径。
            return Optional.empty();
        }
        Instant startedAt = Instant.now();
        Long metricId = null;
        String securedSql = null;
        long estimatedRows = 0;
        try {
            QueryRequest.TimeRange timeRange = request.timeRange();
            if (timeRange == null || timeRange.start().isAfter(timeRange.end())) {
                return Optional.empty(); // 交给隔离路径按原错误处理
            }
            String scopeKey = snapshotScope(tenantContext);
            String fingerprint = canonicalizer == null
                    ? null : canonicalizer.fingerprint(request, scopeKey);
            String idempotencyScope = fingerprint == null ? scopeKey : scopeKey + ":" + fingerprint;

            MetricDefinition metric = metricService.getEnabled(request.metricId());
            metricId = metric.getId();
            String cacheKey = resultCache.key(request.metricId(), metric.getVersion(), request);
            Optional<QueryResultCache.CachedResult> hit = timers.record("result_cache_get",
                    () -> resultCache.peek(cacheKey));
            if (hit.isEmpty()) {
                // 未命中：交由隔离池路径（会再次 lookup 并正常计 miss / claim / 回源）。
                return Optional.empty();
            }

            // 命中后才做完整的查询意图校验（groupBy/filters 白名单、等价、行级策略）——校验通过才允许返回缓存。
            List<MetricCompiler.Filter> filters = request.filters().stream()
                    .map(filter -> new MetricCompiler.Filter(filter.field(), filter.op(), filter.value()))
                    .toList();
            var compiled = timers.record("compile", () -> metricCompiler.compile(metric, request.groupBy(),
                    filters, timeRange.start(), timeRange.end(), request.limit()));
            final String finalSql = timers.record("policy_inject",
                    () -> policyInjector.inject(compiled.sql(), tenantColumn, tenantContext));
            securedSql = finalSql;

            // 与 execute 相同的前置顺序：限流 → requestId 绑定 → 快照读取。
            timers.recordRunnable("rate_limit", () -> rateLimiter.check(scopeKey));
            if (fingerprint != null) {
                boolean consistent = timers.record("idempotency_bind",
                        () -> snapshotStore.bindRequestFingerprint(scopeKey, request.requestId(), fingerprint));
                if (!consistent) {
                    throw new GatewayException(ErrorCode.IDEMPOTENCY_CONFLICT,
                            "requestId was already used with different parameters");
                }
            }
            Optional<QueryResult> snapshot = timers.record("snapshot_read",
                    () -> snapshotStore.get(idempotencyScope, request.requestId()));
            if (snapshot.isPresent()) {
                return snapshot;
            }
            resultCache.recordHit(hit.get().rows() == null || hit.get().rows().isEmpty());
            return Optional.of(finishFromResultCache(request, tenantContext, metric, finalSql, hit.get(),
                    startedAt, idempotencyScope, true));
        } catch (GatewayException exception) {
            recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows, startedAt, exception);
            throw exception;
        } catch (RuntimeException exception) {
            recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows, startedAt, exception);
            throw exception;
        }
    }

    private Map<String, Object> maskSensitiveFields(Map<String, Object> row) {
        Map<String, Object> masked = new LinkedHashMap<>(row);
        masked.replaceAll((key, value) -> isSensitiveField(key) && value != null
                ? fieldMasker.mask(String.valueOf(value)) : value);
        return masked;
    }

    private boolean isSensitiveField(String fieldName) {
        String normalized = fieldName.toLowerCase();
        return normalized.contains("phone") || normalized.contains("mobile")
                || normalized.contains("credit_code") || normalized.contains("id_card");
    }

    private String snapshotScope(TenantContext context) {
        if (context.tenantId() != null && !context.tenantId().isBlank()
                && !"platform".equals(context.tenantId())) {
            return "tenant:" + context.tenantId();
        }
        return "actor:" + context.role() + ":" + context.actorId();
    }

    private void recordBlockedAttempt(QueryRequest request, TenantContext tenantContext,
                                      Long metricId, String securedSql, long estimatedRows,
                                      Instant startedAt, RuntimeException exception) {
        String verdict = exception instanceof GatewayException gatewayException
                ? verdictFor(gatewayException.errorCode()) : "FAILED";
        String reason = exception.getMessage() == null
                ? exception.getClass().getSimpleName() : exception.getMessage();
        recordBlockedAttempt(request, tenantContext, metricId, securedSql, estimatedRows,
                startedAt, verdict, reason);
    }

    private void recordBlockedAttempt(QueryRequest request, TenantContext tenantContext,
                                      Long metricId, String securedSql, long estimatedRows,
                                      Instant startedAt, String verdict, String reason) {
        auditService.record(new AuditEvent(request.requestId(), tenantContext.tenantId(),
                tenantContext.auditCaller(), metricId, securedSql, request.candidateSql(), verdict,
                reason, estimatedRows,
                java.time.Duration.between(startedAt, Instant.now()).toMillis(), null));
    }

    private String verdictFor(ErrorCode errorCode) {
        return switch (errorCode) {
            case ACCESS_DENIED -> "DENIED";
            case SQL_POLICY_BLOCKED -> "BLOCKED";
            case METRIC_DRIFT -> "DRIFT";
            case COST_GATE_REJECTED -> "COST_REJECTED";
            case QUERY_TIMEOUT -> "TIMEOUT";
            default -> "REJECTED";
        };
    }

    public record QueryResult(String requestId, String snapshotId, int metricVersion,
                              List<Map<String, Object>> rows, long costMs,
                              boolean equivalenceVerified) {
        public QueryResult(String requestId, String snapshotId, int metricVersion,
                           List<Map<String, Object>> rows, long costMs) {
            this(requestId, snapshotId, metricVersion, rows, costMs, true);
        }
    }
}

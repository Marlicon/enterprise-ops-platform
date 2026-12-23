package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.audit.AuditEvent;
import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.MetricDefinitionRequest;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.gateway.mapper.MetricMapper;
import com.enterpriseops.platform.parser.MetricTemplateValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class MetricService {

    private final MetricMapper metricMapper;
    private final ObjectMapper objectMapper;
    private final MetricDefinitionCache cache;
    private final MetricTemplateValidator templateValidator;
    private final AuditService auditService;
    private final boolean explainDryRun;
    private final NamedParameterJdbcTemplate explainJdbcTemplate;

    @Autowired
    public MetricService(MetricMapper metricMapper,
                         ObjectMapper objectMapper,
                         MetricDefinitionCache cache,
                         MetricTemplateValidator templateValidator,
                         AuditService auditService,
                         @Value("${query.metric.explain-dry-run:false}") boolean explainDryRun,
                         @Autowired(required = false) NamedParameterJdbcTemplate explainJdbcTemplate) {
        this.metricMapper = metricMapper;
        this.objectMapper = objectMapper;
        this.cache = cache;
        this.templateValidator = templateValidator;
        this.auditService = auditService;
        this.explainDryRun = explainDryRun;
        this.explainJdbcTemplate = explainJdbcTemplate;
    }

    /** 兼容既有单测：不启用 EXPLAIN dry-run、不写变更审计。 */
    public MetricService(MetricMapper metricMapper, ObjectMapper objectMapper, MetricDefinitionCache cache) {
        this(metricMapper, objectMapper, cache, new MetricTemplateValidator(), null, false, null);
    }

    public List<MetricDefinition> list(String domain, String status) {
        return metricMapper.findByDomainAndStatus(domain, status);
    }

    /**
     * 读取启用的指标定义（口径信任根），走 Cache-Aside：
     * 命中缓存直接返回；未命中回源 DB 并回填；指标不存在则写空值哨兵防穿透。
     * 方法签名与抛错行为保持不变，查询主链路无需改动。
     */
    public MetricDefinition getEnabled(String metricName) {
        MetricDefinitionCache.Lookup lookup = cache.lookup(metricName);
        if (lookup.hit()) {
            if (lookup.negative()) {
                throw new GatewayException(ErrorCode.METRIC_NOT_FOUND, "metric is not enabled: " + metricName);
            }
            return lookup.metric();
        }
        MetricDefinition metric = metricMapper.findEnabledByName(metricName);
        if (metric == null) {
            cache.putNegative(metricName);
            throw new GatewayException(ErrorCode.METRIC_NOT_FOUND, "metric is not enabled: " + metricName);
        }
        cache.put(metric);
        return metric;
    }

    @Transactional(transactionManager = "gatewayTransactionManager")
    public MetricDefinition register(MetricDefinitionRequest request) {
        String rendered = validateTemplate(request.sqlTemplate(), null);
        try {
            MetricDefinition metric = new MetricDefinition();
            metric.setDomain(request.domain());
            metric.setMetricName(request.metricName());
            metric.setBusinessDefinition(request.businessDefinition());
            metric.setGrain(request.grain());
            metric.setTimeDimension(request.timeDimension());
            metric.setSqlTemplate(request.sqlTemplate());
            metric.setAllowedDimensions(objectMapper.writeValueAsString(request.allowedDimensions()));
            metric.setAllowedFilters(objectMapper.writeValueAsString(request.allowedFilters()));
            metric.setOwner(request.owner());
            metric.setVersion(1);
            metric.setStatus("ENABLED");
            metricMapper.insert(metric);
            // 写后删缓存：避免旧口径（或空值哨兵）继续命中。
            cache.evict(request.metricName());
            recordMetricChange(metric, rendered, "METRIC_REGISTERED");
            return metric;
        } catch (GatewayException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR, "metric registration failed", exception);
        }
    }

    /**
     * 口径演进：更新指标口径并递增版本，写后删缓存。
     * version 随审计记录落到每次查询的快照里，便于追溯当时用的是哪一版口径。
     */
    @Transactional(transactionManager = "gatewayTransactionManager")
    public MetricDefinition update(String metricName, MetricDefinitionRequest request) {
        MetricDefinition existing = metricMapper.findEnabledByName(metricName);
        if (existing == null) {
            throw new GatewayException(ErrorCode.METRIC_NOT_FOUND, "metric is not found: " + metricName);
        }
        String rendered = validateTemplate(request.sqlTemplate(), existing.getId());
        try {
            existing.setSqlTemplate(request.sqlTemplate());
            existing.setAllowedDimensions(objectMapper.writeValueAsString(request.allowedDimensions()));
            existing.setAllowedFilters(objectMapper.writeValueAsString(request.allowedFilters()));
            existing.setTimeDimension(request.timeDimension());
            existing.setVersion(existing.getVersion() + 1);
            metricMapper.updateById(existing);
            cache.evict(metricName);
            recordMetricChange(existing, rendered, "METRIC_UPDATED");
            return existing;
        } catch (GatewayException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR, "metric update failed", exception);
        }
    }

    /**
     * 校验 sqlTemplate：AST 静态校验 + 可选 EXPLAIN dry-run。
     * 模板是全链路唯一真正执行的输入，必须先过白名单再落库。
     */
    private String validateTemplate(String sqlTemplate, Long metricId) {
        String rendered;
        try {
            rendered = templateValidator.validate(sqlTemplate);
        } catch (GatewayException exception) {
            recordBlockedMetricChange(sqlTemplate, metricId, exception.getMessage());
            throw exception;
        }
        if (explainDryRun) {
            if (explainJdbcTemplate == null) {
                throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                        "EXPLAIN dry-run is enabled but no datasource is configured");
            }
            try {
                explainJdbcTemplate.queryForList("EXPLAIN " + rendered, new MapSqlParameterSource());
            } catch (GatewayException exception) {
                throw exception;
            } catch (Exception exception) {
                recordBlockedMetricChange(sqlTemplate, metricId, "EXPLAIN dry-run failed");
                throw new GatewayException(ErrorCode.SQL_POLICY_BLOCKED,
                        "sqlTemplate failed EXPLAIN dry-run: " + exception.getMessage(), exception);
            }
        }
        return rendered;
    }

    private void recordMetricChange(MetricDefinition metric, String rendered, String verdict) {
        if (auditService == null) {
            return;
        }
        auditService.record(new AuditEvent(
                "metric-change-" + UUID.randomUUID(), null, metric.getOwner(), metric.getId(),
                rendered, null, verdict, null, 0, 0, null));
    }

    private void recordBlockedMetricChange(String sqlTemplate, Long metricId, String reason) {
        if (auditService == null) {
            return;
        }
        auditService.record(new AuditEvent(
                "metric-change-" + UUID.randomUUID(), null, null, metricId,
                sqlTemplate, null, "METRIC_BLOCKED", reason, 0, 0, null));
    }
}

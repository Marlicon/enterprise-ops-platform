package com.enterpriseops.platform.dto;

import com.enterpriseops.platform.entity.MetricDefinition;

/**
 * 指标定义对外响应。
 *
 * <p>默认不暴露 {@code sqlTemplate}——它是口径实现细节，只对管理员可见。
 * 普通用户通过 /metrics 能力发现接口只能看到"能查什么"（指标名、含义、维度、过滤字段、版本、状态）。</p>
 */
public record MetricDefinitionResponse(
        Long id,
        String domain,
        String metricName,
        String businessDefinition,
        String grain,
        String timeDimension,
        String sqlTemplate,
        String allowedDimensions,
        String allowedFilters,
        String owner,
        Integer version,
        String status
) {
    /** 普通能力发现：不含 sqlTemplate。 */
    public static MetricDefinitionResponse from(MetricDefinition metric) {
        return of(metric, false);
    }

    /** 管理员详情：含 sqlTemplate，仅用于编辑口径。 */
    public static MetricDefinitionResponse fromAdmin(MetricDefinition metric) {
        return of(metric, true);
    }

    private static MetricDefinitionResponse of(MetricDefinition metric, boolean includeSql) {
        return new MetricDefinitionResponse(metric.getId(), metric.getDomain(), metric.getMetricName(),
                metric.getBusinessDefinition(), metric.getGrain(), metric.getTimeDimension(),
                includeSql ? metric.getSqlTemplate() : null,
                metric.getAllowedDimensions(), metric.getAllowedFilters(), metric.getOwner(),
                metric.getVersion(), metric.getStatus());
    }
}

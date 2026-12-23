package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.entity.MetricDefinition;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MetricCompilerTest {

    private final MetricCompiler compiler = new MetricCompiler(new ObjectMapper());

    @Test
    void compilesOnlyAllowlistedDimensionsAndFilters() {
        MetricDefinition metric = metric();

        MetricCompiler.CompiledMetric result = compiler.compile(metric, List.of("status"),
                Map.of("status", "APPROVED"), LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), 100);

        assertEquals("SELECT status, SUM(total_amount) FROM sales_order WHERE status = :status " +
                "AND ordered_at BETWEEN :start AND :end GROUP BY status LIMIT 100", result.sql());
    }

    @Test
    void rejectsUnknownDimension() {
        assertThrows(GatewayException.class, () -> compiler.compile(metric(), List.of("email"),
                Map.of(), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 100));
    }

    @Test
    void compilesSupportedComparisonOperator() {
        MetricCompiler.CompiledMetric result = compiler.compile(metric(), List.of("status"),
                List.of(new MetricCompiler.Filter("status", "NE", "REJECTED")),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 100);

        assertEquals("SELECT status, SUM(total_amount) FROM sales_order WHERE status <> :status " +
                "AND ordered_at BETWEEN :start AND :end GROUP BY status LIMIT 100", result.sql());
    }

    @Test
    void rejectsUnsupportedOperator() {
        assertThrows(GatewayException.class, () -> compiler.compile(metric(), List.of("status"),
                List.of(new MetricCompiler.Filter("status", "IN", "APPROVED")),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 100));
    }

    @Test
    void usesConstantForAggregateWithoutGrouping() {
        MetricCompiler.CompiledMetric result = compiler.compile(metric(), List.of(),
                Map.of(), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 100);

        assertEquals("SELECT 1, SUM(total_amount) FROM sales_order WHERE 1 = 1 " +
                "AND ordered_at BETWEEN :start AND :end GROUP BY 1 LIMIT 100", result.sql());
    }

    private MetricDefinition metric() {
        MetricDefinition metric = new MetricDefinition();
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[\"status\"]");
        metric.setTimeDimension("ordered_at");
        metric.setSqlTemplate("SELECT {groupBy}, SUM(total_amount) FROM sales_order WHERE {filters} " +
                "AND {timeRange} GROUP BY {groupBy} LIMIT {limit}");
        metric.setVersion(1);
        return metric;
    }
}

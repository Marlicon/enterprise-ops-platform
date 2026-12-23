package com.enterpriseops.platform.dto;

import com.enterpriseops.platform.entity.MetricDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MetricDefinitionResponseTest {

    private MetricDefinition metric() {
        MetricDefinition metric = new MetricDefinition();
        metric.setMetricName("orders");
        metric.setSqlTemplate("SELECT {groupBy}, COUNT(*) FROM sales_order LIMIT {limit}");
        metric.setAllowedDimensions("[\"status\"]");
        metric.setAllowedFilters("[\"status\"]");
        metric.setVersion(3);
        metric.setStatus("ENABLED");
        return metric;
    }

    @Test
    void publicResponseDoesNotLeakSqlTemplate() {
        MetricDefinitionResponse response = MetricDefinitionResponse.from(metric());
        assertNull(response.sqlTemplate(), "普通能力发现接口不得暴露 sqlTemplate");
        assertEquals("orders", response.metricName());
        assertEquals(3, response.version());
    }

    @Test
    void adminResponseIncludesSqlTemplate() {
        MetricDefinitionResponse response = MetricDefinitionResponse.fromAdmin(metric());
        assertEquals("SELECT {groupBy}, COUNT(*) FROM sales_order LIMIT {limit}", response.sqlTemplate());
    }
}

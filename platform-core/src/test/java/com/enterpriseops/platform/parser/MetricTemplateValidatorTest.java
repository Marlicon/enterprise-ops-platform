package com.enterpriseops.platform.parser;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricTemplateValidatorTest {

    private final MetricTemplateValidator validator = new MetricTemplateValidator();

    private static final String VALID =
            "SELECT {groupBy}, COUNT(*) AS cnt FROM sales_order "
                    + "WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}";

    @Test
    void acceptsValidTemplateAndRendersExplainableSql() {
        String rendered = validator.validate(VALID);

        assertTrue(rendered.matches("(?is).*from sales_order.*group by status.*limit 100.*"));
        assertTrue(rendered.contains("1 = 1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // 写操作 / 多语句
            "UPDATE sales_order SET status = 'X' WHERE {timeRange} LIMIT {limit}",
            "DELETE FROM sales_order WHERE {timeRange} LIMIT {limit}",
            "SELECT {groupBy} FROM sales_order WHERE {timeRange} LIMIT {limit}; DROP TABLE sales_order",
            // 表白名单
            "SELECT {groupBy} FROM secret_orders WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy} FROM mysql.user WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            // 列白名单
            "SELECT {groupBy}, password_hash FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy} FROM sales_order WHERE secret_col = 1 AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            // 聚合函数白名单
            "SELECT {groupBy}, GROUP_CONCAT(status) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, JSON_OBJECT('a', status) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            // 危险函数
            "SELECT {groupBy}, SLEEP(5) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, LOAD_FILE('/etc/passwd') FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, BENCHMARK(1000000, MD5('x')) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, UPDATEXML(1,2,3) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            // UNION / 子查询 / CTE
            "SELECT {groupBy} FROM sales_order WHERE {timeRange} UNION SELECT 1 LIMIT {limit}",
            "SELECT {groupBy} FROM (SELECT status FROM sales_order) t WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy} FROM sales_order WHERE status IN (SELECT status FROM sales_order) AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "WITH x AS (SELECT status FROM sales_order) SELECT {groupBy} FROM x WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            // 占位符缺失 / 未知
            "SELECT {groupBy}, COUNT(*) FROM sales_order WHERE {filters} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, COUNT(*) FROM sales_order WHERE {timeRange} GROUP BY {groupBy}",
            "SELECT {groupBy}, COUNT(*) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {unknown}",
            "SELECT {groupBy}, COUNT(*) FROM sales_order WHERE {timeRange} GROUP BY {groupBy} LIMIT {limit} {evil}",
            // groupBy 未成对出现
            "SELECT 1, COUNT(*) FROM sales_order WHERE {timeRange} GROUP BY 1 LIMIT {limit} {groupBy}",
            // 无法解析
            "this is not sql {timeRange} {limit}"
    })
    void rejectsMaliciousTemplates(String template) {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate(template));
        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void rejectsBlankTemplate() {
        GatewayException exception = assertThrows(GatewayException.class, () -> validator.validate("   "));
        assertEquals(ErrorCode.SQL_POLICY_BLOCKED, exception.errorCode());
    }

    @Test
    void acceptsAllSeedTemplates() {
        String[] seeds = {
            "SELECT {groupBy}, COUNT(*) AS order_count FROM sales_order WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, SUM(total_amount) AS total_amount FROM sales_order WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, COUNT(*) AS ticket_count FROM service_ticket WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, SUM(amount) AS contract_amount FROM service_contract WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, AVG(CASE WHEN st.resolved_at > st.sla_deadline THEN 1 ELSE 0 END) AS ticket_sla_breach_rate FROM service_ticket st JOIN enterprise_customer ec ON st.enterprise_id = ec.id WHERE {filters} AND {timeRange} AND st.resolved_at IS NOT NULL GROUP BY {groupBy} LIMIT {limit}",
            "SELECT {groupBy}, AVG(ts.score) AS ticket_satisfaction_avg FROM ticket_satisfaction ts JOIN service_ticket st ON ts.ticket_id = st.id JOIN enterprise_customer ec ON st.enterprise_id = ec.id WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}"
        };
        for (String seed : seeds) {
            assertDoesNotThrow(() -> validator.validate(seed));
        }
        String[] aggregateMetrics = {
            "sales_order_count", "sales_amount_by_product", "ticket_count",
            "active_contract_amount", "contract_expiring_amount", "renewal_amount",
            "ticket_backlog_count"
        };
        for (String metric : aggregateMetrics) {
            assertDoesNotThrow(() -> validator.validate(
                "SELECT {groupBy}, SUM(value) AS total FROM agent_metric_daily_dim "
                    + "WHERE metric_id = '" + metric + "' AND {filters} AND {timeRange} "
                    + "GROUP BY {groupBy} LIMIT {limit}"));
        }
        for (String metric : new String[]{
            "ticket_sla_breach_rate", "ticket_satisfaction_avg", "lead_conversion_rate"
        }) {
            assertDoesNotThrow(() -> validator.validate(
                "SELECT {groupBy}, AVG(value) AS total FROM agent_metric_daily_dim "
                    + "WHERE metric_id = '" + metric + "' AND {filters} AND {timeRange} "
                    + "GROUP BY {groupBy} LIMIT {limit}"));
        }
    }
}

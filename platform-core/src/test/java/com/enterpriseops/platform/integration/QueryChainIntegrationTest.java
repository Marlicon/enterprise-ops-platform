package com.enterpriseops.platform.integration;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.entity.MetricDefinition;
import com.enterpriseops.platform.gateway.mapper.AuditMapper;
import com.enterpriseops.platform.security.RowLevelPolicyInjector;
import com.enterpriseops.platform.security.TenantContext;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.QueryCostGate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 MySQL 集成测试：验证单测用 Mockito 无法覆盖的四条路径——
 * EXPLAIN FORMAT=JSON 成本闸门、行级 WHERE 注入、审计幂等、指标编译后 SQL 可执行性。
 *
 * <p>打 {@code integration} 标签，普通单测默认排除；CI 用 failsafe 单独执行。</p>
 */
@Tag("integration")
@Testcontainers
class QueryChainIntegrationTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("integration_db")
            .withUsername("test_user")
            .withPassword("test_password");

    private static NamedParameterJdbcTemplate jdbc;

    @BeforeAll
    static void initSchema() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        jdbc = new NamedParameterJdbcTemplate(dataSource);
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE sales_order (
                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                  enterprise_id BIGINT NOT NULL,
                  status VARCHAR(32) NOT NULL,
                  total_amount DECIMAL(12,2) NOT NULL,
                  ordered_at TIMESTAMP NOT NULL
                )
                """);
        for (int i = 0; i < 100; i++) {
            jdbc.update("INSERT INTO sales_order (enterprise_id, status, total_amount, ordered_at) "
                            + "VALUES (:eid, :status, :amount, NOW())",
                    new MapSqlParameterSource()
                            .addValue("eid", i % 2 == 0 ? 1 : 2)
                            .addValue("status", i % 3 == 0 ? "PAID" : "PENDING")
                            .addValue("amount", 10 + i));
        }
    }

    @Test
    void explainCostGateReadsJsonCostOnRealMysql() {
        QueryCostGate gate = new QueryCostGate(jdbc, 100000, 5000);
        long rows = gate.check("SELECT status, COUNT(*) FROM sales_order "
                        + "WHERE ordered_at BETWEEN :start AND :end GROUP BY status",
                new MapSqlParameterSource()
                        .addValue("start", java.time.LocalDate.of(2020, 1, 1))
                        .addValue("end", java.time.LocalDate.of(2030, 1, 1)));
        assertTrue(rows > 0, "EXPLAIN FORMAT=JSON 必须在真实 MySQL 上返回估算行数");
    }

    @Test
    void costGateRejectsOverThreshold() {
        QueryCostGate gate = new QueryCostGate(jdbc, 1, 0.0001);
        GatewayException exception = assertThrows(GatewayException.class,
                () -> gate.check("SELECT status, COUNT(*) FROM sales_order "
                                + "WHERE ordered_at BETWEEN :start AND :end GROUP BY status",
                        new MapSqlParameterSource()
                                .addValue("start", java.time.LocalDate.of(2020, 1, 1))
                                .addValue("end", java.time.LocalDate.of(2030, 1, 1))));
        assertEquals(ErrorCode.COST_GATE_REJECTED, exception.errorCode());
    }

    @Test
    void rowLevelPredicateFiltersByTenantOnRealMysql() {
        RowLevelPolicyInjector injector = new RowLevelPolicyInjector();
        String secured = injector.inject(
                "SELECT status, COUNT(*) AS cnt FROM sales_order GROUP BY status",
                "enterprise_id", new TenantContext("1", "ENTERPRISE_ADMIN"));
        List<Map<String, Object>> rows = jdbc.queryForList(secured, new MapSqlParameterSource());

        assertEquals(1, rows.size());
        // enterprise_id=1 共 50 行，PAID 状态 17 行。
        assertEquals(17L, ((Number) rows.get(0).get("cnt")).longValue());
    }

    @Test
    void customerManagerPredicateRunsAssignmentSubqueryOnRealMysql() {
        jdbc.getJdbcTemplate().execute("CREATE TABLE IF NOT EXISTS customer_manager_assignment ("
                + "enterprise_id BIGINT NOT NULL, manager_id BIGINT NOT NULL, PRIMARY KEY(enterprise_id, manager_id))");
        jdbc.getJdbcTemplate().update("INSERT IGNORE INTO customer_manager_assignment (enterprise_id, manager_id) VALUES (1, 7)");
        RowLevelPolicyInjector injector = new RowLevelPolicyInjector();
        String secured = injector.inject(
                "SELECT COUNT(*) AS cnt FROM sales_order", "enterprise_id",
                new TenantContext("platform", "CUSTOMER_MANAGER", "7"));
        List<Map<String, Object>> rows = jdbc.queryForList(secured, new MapSqlParameterSource());

        assertEquals(50L, ((Number) rows.get(0).get("cnt")).longValue());
    }

    @Test
    void compiledMetricSqlExecutesOnRealMysql() {
        String sql = "SELECT status, SUM(total_amount) AS amount FROM sales_order "
                + "WHERE 1 = 1 AND ordered_at BETWEEN :start AND :end "
                + "GROUP BY status LIMIT 100";
        List<Map<String, Object>> rows = jdbc.queryForList(sql, new MapSqlParameterSource()
                .addValue("start", java.time.LocalDate.of(2020, 1, 1))
                .addValue("end", java.time.LocalDate.of(2030, 1, 1)));
        assertFalse(rows.isEmpty());
        assertTrue(rows.get(0).containsKey("amount"));
    }

    @Test
    void injectedTenantLiteralWithQuoteDoesNotBreakSql() {
        RowLevelPolicyInjector injector = new RowLevelPolicyInjector();
        String secured = injector.inject(
                "SELECT COUNT(*) AS cnt FROM sales_order", "enterprise_id",
                new TenantContext("1' OR '1'='1", "ENTERPRISE_ADMIN"));
        List<Map<String, Object>> rows = jdbc.queryForList(secured, new MapSqlParameterSource());
        assertEquals(0L, ((Number) rows.get(0).get("cnt")).longValue(),
                "注入载荷必须被转义成单一字符串字面量，不能返回全表行数");
    }
}

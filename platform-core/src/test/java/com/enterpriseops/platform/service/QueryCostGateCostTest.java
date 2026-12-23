package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 成本闸门双维度测试：
 * 1. rows 低但 query_cost 高时必须拒绝（rows 维度漏过的场景）；
 * 2. 顶层 query_cost 取值正确，不递归累加嵌套 cost；
 * 3. JSON 解析失败退化为 rows 判定。
 */
class QueryCostGateCostTest {

    private static final String EXPLAIN_JSON_HIGH_COST = """
            {
              "query_block": {
                "select_id": 1,
                "cost_info": { "query_cost": "10616.00" },
                "grouping_operation": {
                  "table": {
                    "table_name": "sales_order",
                    "rows_produced_per_join": 11047,
                    "cost_info": {
                      "prefix_cost": "10616.00",
                      "query_cost": "10616.00"
                    }
                  }
                }
              }
            }
            """;

    @Test
    void rowsLowButCostHigh_rejected() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenReturn(List.of(Map.of("EXPLAIN", EXPLAIN_JSON_HIGH_COST)));
        QueryCostGate gate = new QueryCostGate(jdbc, 100000, 5000);

        GatewayException ex = assertThrows(GatewayException.class,
                () -> gate.check("SELECT status, COUNT(*) FROM sales_order GROUP BY status",
                        new MapSqlParameterSource()));
        assertEquals(ErrorCode.COST_GATE_REJECTED, ex.errorCode());
        assertTrue(ex.getMessage().contains("cost"));
    }

    @Test
    void topLevelCostOnly_noDoubleCounting() {
        // 嵌套节点也带 query_cost=10616，若递归累加会得 21232。
        // 正确实现只取顶层，得 10616。
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenReturn(List.of(Map.of("EXPLAIN", EXPLAIN_JSON_HIGH_COST)));
        QueryCostGate gate = new QueryCostGate(jdbc, 100000, 15000);

        // 若重复累加会超过 15000 被拒；正确取值 10616 < 15000 放行。
        long rows = gate.check("SELECT 1", new MapSqlParameterSource());
        assertEquals(11047, rows);
    }

    @Test
    void legacyExplainRowsOnly_stillWorks() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenReturn(List.of(Map.of("rows", 500L)));
        QueryCostGate gate = new QueryCostGate(jdbc, 100000, 5000);
        assertEquals(500L, gate.check("SELECT 1", new MapSqlParameterSource()));
    }

    @Test
    void legacyRowsExceed_rejected() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenReturn(List.of(Map.of("rows", 200000L)));
        QueryCostGate gate = new QueryCostGate(jdbc, 100000, 5000);
        assertThrows(GatewayException.class,
                () -> gate.check("SELECT 1", new MapSqlParameterSource()));
    }
}

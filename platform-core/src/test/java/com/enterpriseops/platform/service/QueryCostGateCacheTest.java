package com.enterpriseops.platform.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** EXPLAIN 短期缓存：同 SQL + 同参数只解释一次，阈值变更后缓存必须失效。 */
class QueryCostGateCacheTest {

    @SuppressWarnings("unchecked")
    private NamedParameterJdbcTemplate jdbcTemplate() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
                .thenReturn((List) List.of(Map.of("rows", 10)));
        return jdbc;
    }

    @Test
    void cachesExplainForSameSqlAndParameters() {
        NamedParameterJdbcTemplate jdbc = jdbcTemplate();
        QueryCostGate gate = new QueryCostGate(jdbc, 1000, 5000, 30, null);
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("start", "2026-01-01");

        assertEquals(10, gate.check("SELECT 1", params));
        assertEquals(10, gate.check("SELECT 1", params));

        verify(jdbc, times(1)).queryForList(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void thresholdChangeInvalidatesCache() {
        NamedParameterJdbcTemplate jdbc = jdbcTemplate();
        QueryCostGate gate = new QueryCostGate(jdbc, 1000, 5000, 30, null);
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("start", "2026-01-01");

        gate.check("SELECT 1", params);
        gate.setThresholds(10L, null); // 旧缓存的 rows=10 仍合法，但必须重新 EXPLAIN
        gate.check("SELECT 1", params);

        verify(jdbc, times(2)).queryForList(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void differentParametersAreDifferentDigest() {
        NamedParameterJdbcTemplate jdbc = jdbcTemplate();
        QueryCostGate gate = new QueryCostGate(jdbc, 1000, 5000, 30, null);

        gate.check("SELECT 1", new MapSqlParameterSource().addValue("start", "2026-01-01"));
        gate.check("SELECT 1", new MapSqlParameterSource().addValue("start", "2026-02-01"));

        verify(jdbc, times(2)).queryForList(anyString(), any(MapSqlParameterSource.class));
    }
}

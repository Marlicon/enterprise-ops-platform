package com.enterpriseops.platform.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import javax.sql.DataSource;

/**
 * 统一给 JDBC 查询加执行超时兜底。
 *
 * <p>成本闸门用 EXPLAIN 估算，估算可能低估（实测 rows 估 11047、实际 p50 7.7s）。
 * 一旦漏过，慢查询会一直占着连接。queryTimeout 是最后一道硬兜底：
 * Spring 在每个 PreparedStatement 上调用 setQueryTimeout，MySQL 到点中断查询并抛
 * QueryTimeoutException，连接被释放。</p>
 *
 * <p>默认值 5s：正常指标 p50 &lt;300ms，5s 足够宽松；全表聚合 7.7s 会被中断。
 * 可通过 QUERY_EXECUTION_TIMEOUT_SECONDS 调整。</p>
 *
 * <p>加 {@code @ConditionalOnMissingBean} 是为了让网关服务能覆盖成"业务从库数据源"，
 * 而业务服务沿用默认主库。</p>
 */
@Configuration
public class QueryTimeoutConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "jdbcTemplate")
    public JdbcTemplate jdbcTemplate(DataSource dataSource,
                                      @Value("${query.execution.timeout-seconds:5}") int timeoutSeconds) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.setQueryTimeout(timeoutSeconds);
        return jdbcTemplate;
    }

    @Bean
    @ConditionalOnMissingBean(name = "namedParameterJdbcTemplate")
    public NamedParameterJdbcTemplate namedParameterJdbcTemplate(JdbcTemplate jdbcTemplate) {
        return new NamedParameterJdbcTemplate(jdbcTemplate);
    }
}

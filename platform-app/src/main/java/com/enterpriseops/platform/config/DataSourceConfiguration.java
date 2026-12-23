package com.enterpriseops.platform.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;

/**
 * v4 单服务数据源拓扑（单 MySQL 实例，保留 business_db / gateway_db 两个 schema 名）：
 *
 * <ul>
 *   <li>{@code dataSource}（@Primary）：business_db 可写连接池，业务 Mapper 与默认
 *       {@code @Transactional} 使用；</li>
 *   <li>{@code gatewayDataSource}：gateway_db，指标定义 / 审计 / 快照等网关侧 Mapper 使用；</li>
 *   <li>{@code businessReadonlyDataSource}：business_db 只读连接池，受控指标查询的
 *       JdbcTemplate 使用（只读账号 + 只读会话 + queryTimeout 兜底）。</li>
 * </ul>
 *
 * <p>拆成两个 {@code SqlSessionFactory} 而不是让 MyBatis 共用一个数据源：原双服务时代
 * 业务 Mapper 与网关 Mapper 分属两个进程、两个库；合并成一个进程后必须显式按 Mapper
 * 包绑定数据源，否则业务 Mapper 会打到 gateway_db。</p>
 */
@Configuration
public class DataSourceConfiguration {

    @Bean(name = "dataSource")
    @Primary
    public DataSource businessDataSource(
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password:}") String password,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            @Value("${spring.datasource.hikari.connection-timeout:3000}") long connectionTimeoutMs) {
        return hikari(url, username, password, poolSize, connectionTimeoutMs, "business-pool", false);
    }

    @Bean(name = "gatewayDataSource")
    public DataSource gatewayDataSource(
            @Value("${gateway.datasource.url}") String url,
            @Value("${gateway.datasource.username}") String username,
            @Value("${gateway.datasource.password:}") String password,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            @Value("${spring.datasource.hikari.connection-timeout:3000}") long connectionTimeoutMs) {
        return hikari(url, username, password, poolSize, connectionTimeoutMs, "gateway-pool", false);
    }

    @Bean(name = "businessReadonlyDataSource")
    public DataSource businessReadonlyDataSource(
            @Value("${business.datasource.url}") String url,
            @Value("${business.datasource.username}") String username,
            @Value("${business.datasource.password:}") String password,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            @Value("${spring.datasource.hikari.connection-timeout:3000}") long connectionTimeoutMs) {
        return hikari(url, username, password, poolSize, connectionTimeoutMs,
                "business-readonly-pool", true);
    }

    /**
     * 受控指标查询（QueryService / QueryCostGate / EXPLAIN / BusinessAccessGuard）统一走
     * 业务只读连接池，并保留 queryTimeout 硬兜底。覆盖 core 中
     * {@link QueryTimeoutConfiguration} 的兜底 JdbcTemplate。
     */
    @Bean(name = "jdbcTemplate")
    public JdbcTemplate businessJdbcTemplate(
            @Qualifier("businessReadonlyDataSource") DataSource dataSource,
            @Value("${query.execution.timeout-seconds:5}") int timeoutSeconds) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.setQueryTimeout(timeoutSeconds);
        return jdbcTemplate;
    }

    @Bean(name = "namedParameterJdbcTemplate")
    public NamedParameterJdbcTemplate businessNamedParameterJdbcTemplate(
            @Qualifier("jdbcTemplate") JdbcTemplate jdbcTemplate) {
        return new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    /**
     * 运行异常检测的只读查询模板：扫描原始业务表（工单/满意度/订单/合同），
     * 窗口较长、走全表统计，单独给 30s 查询超时，避免占用受控查询的 5s 超时。
     */
    @Bean(name = "anomalyJdbcTemplate")
    public JdbcTemplate anomalyJdbcTemplate(
            @Qualifier("businessReadonlyDataSource") DataSource dataSource) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.setQueryTimeout(30);
        return jdbcTemplate;
    }

    /** 运行异常检测结果（gateway_db 的 anomaly_detection_* 表）用。 */
    @Bean(name = "gatewayJdbcTemplate")
    public JdbcTemplate gatewayJdbcTemplate(
            @Qualifier("gatewayDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean(name = "transactionManager")
    @Primary
    public PlatformTransactionManager businessTransactionManager(
            @Qualifier("dataSource") DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    /** 指标口径注册/更新（MetricService）走 gateway_db 事务，与业务写事务隔离。 */
    @Bean(name = "gatewayTransactionManager")
    public PlatformTransactionManager gatewayTransactionManager(
            @Qualifier("gatewayDataSource") DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    private HikariDataSource hikari(String url, String username, String password,
                                    int poolSize, long connectionTimeoutMs,
                                    String poolName, boolean readOnly) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(username);
        ds.setPassword(password);
        ds.setMaximumPoolSize(poolSize);
        ds.setConnectionTimeout(connectionTimeoutMs);
        ds.setReadOnly(readOnly);
        ds.setPoolName(poolName);
        return ds;
    }
}

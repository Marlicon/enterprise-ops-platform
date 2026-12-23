package com.enterpriseops.platform;

import com.enterpriseops.platform.controller.AuditController;
import com.enterpriseops.platform.controller.MetricController;
import com.enterpriseops.platform.controller.QueryController;
import com.enterpriseops.platform.controller.ServiceTicketController;
import com.enterpriseops.platform.gateway.EnrichedAuditController;
import com.enterpriseops.platform.gateway.mapper.AuditMapper;
import com.enterpriseops.platform.gateway.mapper.MetricMapper;
import com.enterpriseops.platform.gateway.mapper.SqlQueryAuditMapper;
import com.enterpriseops.platform.mapper.EnterpriseCustomerMapper;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import com.enterpriseops.platform.service.QueryService;
import com.enterpriseops.platform.service.ServiceTicketService;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v4 单服务装配冒烟：不连接真实 MySQL / Redis（端口指向不存在的本地端口），
 * 只验证 Spring 上下文能启动、两套数据源 / Mapper 绑定正确、旧路由与旧 Bean 不再装配、
 * 四角色业务与受控查询主链路仍然存在。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:13306/business_db?connectTimeout=300&socketTimeout=300",
        "gateway.datasource.url=jdbc:mysql://127.0.0.1:13306/gateway_db?connectTimeout=300&socketTimeout=300",
        "business.datasource.url=jdbc:mysql://127.0.0.1:13306/business_db?connectTimeout=300&socketTimeout=300&readOnly=true",
        "spring.data.redis.port=16399",
        "spring.data.redis.timeout=300ms",
        "spring.data.redis.connect-timeout=300ms",
        "anomaly.detect.enabled=false"
})
class PlatformApplicationContextTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void singleApplicationWiresBusinessAndGatewayBeans() {
        assertNotNull(context.getBean(ServiceTicketController.class));
        assertNotNull(context.getBean(ServiceTicketService.class));
        assertNotNull(context.getBean(MetricController.class));
        assertNotNull(context.getBean(QueryController.class));
        assertNotNull(context.getBean(QueryService.class));
        assertNotNull(context.getBean(AuditController.class));
        assertNotNull(context.getBean(EnrichedAuditController.class));

        Set<String> beanNames = Set.of(context.getBeanDefinitionNames());
        assertFalse(beanNames.contains("exportController"), "旧导出端点应已退出主路由");
        assertFalse(beanNames.contains("userAdminController"), "用户与角色管理应已退出主路由");
        assertFalse(beanNames.contains("operationLogController"), "旧待办端点应已退出主路由");
        assertFalse(beanNames.contains("slaScanJob"), "旧 SLA 定时扫描应已退出主路由");
        assertFalse(beanNames.contains("outboxRelay"), "outbox / RabbitMQ 链路应已移除");
        assertFalse(beanNames.contains("asyncMessageConsumer"), "outbox / RabbitMQ 链路应已移除");
    }

    @Test
    void mappersAreBoundToTheirOwnDatasource() {
        SqlSessionFactory businessFactory =
                context.getBean("businessSqlSessionFactory", SqlSessionFactory.class);
        SqlSessionFactory gatewayFactory =
                context.getBean("gatewaySqlSessionFactory", SqlSessionFactory.class);

        Set<Class<?>> businessMappers = businessFactory.getConfiguration()
                .getMapperRegistry().getMappers().stream().collect(Collectors.toSet());
        Set<Class<?>> gatewayMappers = gatewayFactory.getConfiguration()
                .getMapperRegistry().getMappers().stream().collect(Collectors.toSet());

        assertTrue(businessMappers.contains(EnterpriseCustomerMapper.class));
        assertTrue(businessMappers.contains(ServiceTicketMapper.class));
        assertFalse(businessMappers.contains(MetricMapper.class),
                "指标定义 Mapper 必须走 gateway_db，不能打到 business_db");
        assertFalse(businessMappers.contains(AuditMapper.class),
                "查询审计 Mapper 必须走 gateway_db，不能打到 business_db");

        assertEquals(Set.of(MetricMapper.class, AuditMapper.class, SqlQueryAuditMapper.class), gatewayMappers);
    }

    @Test
    void datasourceTopologyKeepsBusinessPrimaryAndReadonlyQuerySource() {
        HikariDataSource primary = context.getBean("dataSource", HikariDataSource.class);
        HikariDataSource gateway = context.getBean("gatewayDataSource", HikariDataSource.class);
        HikariDataSource readonly = context.getBean("businessReadonlyDataSource", HikariDataSource.class);

        assertTrue(primary.getJdbcUrl().contains("/business_db"));
        assertFalse(primary.isReadOnly());
        assertTrue(gateway.getJdbcUrl().contains("/gateway_db"));
        assertTrue(readonly.getJdbcUrl().contains("/business_db"));
        assertTrue(readonly.isReadOnly(), "受控查询 JdbcTemplate 必须是只读连接池");

        Set<String> transactionManagers = context.getBeansOfType(PlatformTransactionManager.class).keySet();
        assertTrue(transactionManagers.contains("transactionManager"));
        assertTrue(transactionManagers.contains("gatewayTransactionManager"));
    }

    @Test
    void legacyRoutesAreGoneAndV4RoutesRemain() {
        RequestMappingHandlerMapping mapping =
                context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        Set<String> patterns = mapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .collect(Collectors.toSet());

        assertTrue(patterns.contains("/api/v1/tickets"));
        assertTrue(patterns.contains("/api/v1/tickets/{id}"));
        assertTrue(patterns.contains("/api/v1/queries"));
        assertTrue(patterns.contains("/api/v1/metrics"));
        assertTrue(patterns.contains("/api/v1/audits"));
        assertTrue(patterns.contains("/api/v1/audit-views/enriched"));
        assertTrue(patterns.contains("/api/v1/auth/login"));
        assertTrue(patterns.contains("/api/v1/agent/runtime-anomalies"));
        assertTrue(patterns.contains("/api/v1/agent/runtime-anomalies/status"));
        assertTrue(patterns.contains("/api/v1/agent/runtime-anomalies/refresh"));

        assertFalse(patterns.stream().anyMatch(p -> p.startsWith("/api/v1/admin/users")));
        assertFalse(patterns.stream().anyMatch(p -> p.startsWith("/api/v1/exports")));
        assertFalse(patterns.stream().anyMatch(p -> p.startsWith("/api/v1/todos")));
    }
}

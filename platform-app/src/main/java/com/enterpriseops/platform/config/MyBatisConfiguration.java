package com.enterpriseops.platform.config;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.annotation.MapperScans;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * 两套 MyBatis-Plus 会话工厂，按 Mapper 包绑定数据源：
 *
 * <ul>
 *   <li>{@code com.enterpriseops.platform.mapper}（业务 Mapper）→ business_db；</li>
 *   <li>{@code com.enterpriseops.platform.gateway.mapper}（指标定义 / 查询审计）
 *       → gateway_db。</li>
 * </ul>
 */
@Configuration
@MapperScans({
        @MapperScan(basePackages = "com.enterpriseops.platform.mapper",
                sqlSessionFactoryRef = "businessSqlSessionFactory"),
        @MapperScan(basePackages = "com.enterpriseops.platform.gateway.mapper",
                sqlSessionFactoryRef = "gatewaySqlSessionFactory")
})
public class MyBatisConfiguration {

    @Bean(name = "businessSqlSessionFactory")
    @Primary
    public SqlSessionFactory businessSqlSessionFactory(
            @Qualifier("dataSource") DataSource dataSource) throws Exception {
        return build(dataSource);
    }

    @Bean(name = "gatewaySqlSessionFactory")
    public SqlSessionFactory gatewaySqlSessionFactory(
            @Qualifier("gatewayDataSource") DataSource dataSource) throws Exception {
        return build(dataSource);
    }

    private SqlSessionFactory build(DataSource dataSource) throws Exception {
        MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(configuration);
        return factory.getObject();
    }
}

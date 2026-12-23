package com.enterpriseops.platform.security;

import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.interceptor.SaInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 统一配置认证令牌的基本行为。
 *
 * <p>真正的登录逻辑由调用方或认证服务负责；网关只读取已经认证的上下文。</p>
 */
@Configuration
public class SaTokenConfiguration implements WebMvcConfigurer {

    @Bean
    @Primary
    public SaTokenConfig saTokenConfig() {
        return new SaTokenConfig()
                .setTokenName("Authorization")
                .setTimeout(3600)
                .setIsReadHeader(true)
                .setIsReadCookie(false)
                .setTokenSessionCheckLogin(true);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handler -> cn.dev33.satoken.stp.StpUtil.checkLogin()))
                .addPathPatterns("/api/**")
                // M6：sql-query 自行解析会话（未登录也留审计）并按契约返回 SQL_UNAUTHENTICATED 机器码，
                // 因此不经过全局登录拦截器（控制器里仍调用 TenantContextResolver，未登录一律 401）。
                .excludePathPatterns("/api/v1/auth/login", "/api/v1/health", "/api/v1/agent/sql-query");
    }
}

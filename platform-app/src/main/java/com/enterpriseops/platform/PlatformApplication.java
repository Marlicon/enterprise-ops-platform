package com.enterpriseops.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 项目一 v4 单服务入口。
 *
 * <p>原 business-service / query-gateway-service / api-gateway 三个进程收口为一个：
 * 业务接口、受控指标查询、指标管理与审计、静态前端都从本进程（默认 8080）提供。
 * 主运行依赖只有应用 + MySQL + Redis；不再依赖 Nacos、独立 API 网关、OpenFeign、
 * RabbitMQ / outbox。</p>
 */
@SpringBootApplication
@EnableScheduling
public class PlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlatformApplication.class, args);
    }
}

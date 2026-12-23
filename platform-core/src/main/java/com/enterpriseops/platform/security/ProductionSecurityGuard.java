package com.enterpriseops.platform.security;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 生产 profile 启动自检：不满足最小安全基线时直接拒绝启动（fail-fast）。
 *
 * <p>本地开发 / 演示默认 profile 不启用本组件，保证 docker compose 一键复现不受影响。
 * 只有显式 {@code spring.profiles.active=prod} 才强制校验。</p>
 *
 * <p>v4 单服务收口后 Nacos 已从主运行依赖移除，自检只校验 DB / Redis 强口令与
 * 禁止 {@code {noop}} 明文口令。</p>
 */
@Component
@Profile("prod")
public class ProductionSecurityGuard {

    private static final Logger log = LoggerFactory.getLogger(ProductionSecurityGuard.class);
    private static final List<String> FORBIDDEN_SECRETS = List.of(
            "change-me", "change-me-root", "change-me-readonly", "", "root", "admin", "password");

    private final String dbPassword;
    private final String redisPassword;
    private final boolean allowLegacyNoop;

    public ProductionSecurityGuard(
            @Value("${DB_PASSWORD:}") String dbPassword,
            @Value("${REDIS_PASSWORD:}") String redisPassword,
            @Value("${SECURITY_ALLOW_NOOP:false}") boolean allowLegacyNoop) {
        this.dbPassword = dbPassword;
        this.redisPassword = redisPassword;
        this.allowLegacyNoop = allowLegacyNoop;
    }

    @PostConstruct
    public void verify() {
        List<String> failures = new ArrayList<>();
        if (isWeakSecret(dbPassword)) {
            failures.add("DB_PASSWORD is missing or a known default");
        }
        if (isWeakSecret(redisPassword)) {
            failures.add("REDIS_PASSWORD is missing or a known default");
        }
        if (allowLegacyNoop) {
            failures.add("SECURITY_ALLOW_NOOP must not be enabled in prod");
        }
        if (!failures.isEmpty()) {
            log.error("production security self-check failed: {}", failures);
            throw new IllegalStateException("production security baseline not met: " + failures);
        }
        log.info("production security self-check passed");
    }

    private boolean isWeakSecret(String value) {
        if (value == null) {
            return true;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return FORBIDDEN_SECRETS.contains(normalized) || normalized.length() < 12;
    }
}

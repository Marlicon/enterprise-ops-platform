package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.security.TenantContext;
import com.enterpriseops.platform.security.TenantContextResolver;
import com.enterpriseops.platform.service.AgentRuntimeAnomalyService;
import com.enterpriseops.platform.service.RuntimeAnomalyDetectionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 运行异常接口（M8 起改为“运行时自动检测 + 冻结最新快照”）：
 *
 * <ul>
 *   <li>GET  /api/v1/agent/runtime-anomalies —— 最新一次检测冻结的案例（平台角色可见）；</li>
 *   <li>GET  /api/v1/agent/runtime-anomalies/status —— OPS 查看自动检测周期/最近检测/状态；</li>
 *   <li>POST /api/v1/agent/runtime-anomalies/refresh —— OPS 立即触发一次检测（不依赖定时周期）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/agent/runtime-anomalies")
public class AgentRuntimeAnomalyController {

    private final AgentRuntimeAnomalyService service;
    private final RuntimeAnomalyDetectionService detectionService;
    private final RoleAccessGuard roleAccessGuard;
    private final TenantContextResolver contextResolver;

    public AgentRuntimeAnomalyController(AgentRuntimeAnomalyService service,
                                         RuntimeAnomalyDetectionService detectionService,
                                         RoleAccessGuard roleAccessGuard,
                                         TenantContextResolver contextResolver) {
        this.service = service;
        this.detectionService = detectionService;
        this.roleAccessGuard = roleAccessGuard;
        this.contextResolver = contextResolver;
    }

    @GetMapping
    public Result<List<Map<String, Object>>> list() {
        roleAccessGuard.require(Permissions.ANALYTICS_READ);
        TenantContext context = contextResolver.resolve();
        return Result.success(UUID.randomUUID().toString(), service.list(context), null, null, Instant.now());
    }

    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        roleAccessGuard.requireRole("OPS_ADMIN");
        return Result.success(UUID.randomUUID().toString(), detectionService.status(), null, null, Instant.now());
    }

    @PostMapping("/refresh")
    public Result<Map<String, Object>> refresh() {
        roleAccessGuard.requireRole("OPS_ADMIN");
        return Result.success(UUID.randomUUID().toString(), detectionService.detectNow(), null, null, Instant.now());
    }
}

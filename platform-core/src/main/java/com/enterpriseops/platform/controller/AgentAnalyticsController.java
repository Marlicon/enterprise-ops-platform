package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.service.AgentAnalyticsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/agent/analytics")
public class AgentAnalyticsController {

    private final AgentAnalyticsService service;
    private final RoleAccessGuard roleAccessGuard;

    public AgentAnalyticsController(AgentAnalyticsService service, RoleAccessGuard roleAccessGuard) {
        this.service = service;
        this.roleAccessGuard = roleAccessGuard;
    }

    @GetMapping("/latest-date")
    public Result<Map<String, Object>> latestDate() {
        roleAccessGuard.require(Permissions.ANALYTICS_READ);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("latest_stat_date", service.latestStatDate());
        return Result.success(UUID.randomUUID().toString(), data, null, null, Instant.now());
    }
}

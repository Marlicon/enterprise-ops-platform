package com.enterpriseops.platform.controller;

import jakarta.validation.Valid;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.dto.MetricDefinitionRequest;
import com.enterpriseops.platform.dto.MetricDefinitionResponse;
import com.enterpriseops.platform.service.MetricService;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/metrics")
public class MetricController {

    private final MetricService metricService;
    private final RoleAccessGuard roleAccessGuard;

    public MetricController(MetricService metricService, RoleAccessGuard roleAccessGuard) {
        this.metricService = metricService;
        this.roleAccessGuard = roleAccessGuard;
    }

    @GetMapping
    public Result<List<MetricDefinitionResponse>> list(@RequestParam(required = false) String domain,
                                                       @RequestParam(required = false) String status) {
        roleAccessGuard.require(Permissions.METRIC_READ);
        String requestId = UUID.randomUUID().toString();
        List<MetricDefinitionResponse> data = metricService.list(domain, status).stream()
                .map(MetricDefinitionResponse::from)
                .toList();
        return Result.success(requestId, data, null, null, Instant.now());
    }

    @GetMapping("/{metricName}")
    public Result<MetricDefinitionResponse> get(@PathVariable String metricName) {
        roleAccessGuard.require(Permissions.METRIC_READ);
        String requestId = UUID.randomUUID().toString();
        // 能力发现用途：对外不暴露 sqlTemplate。
        return Result.success(requestId, MetricDefinitionResponse.from(metricService.getEnabled(metricName)),
                null, null, Instant.now());
    }

    /** 管理员专用：返回含 sqlTemplate 的完整定义，供口径编辑使用。 */
    @GetMapping("/admin/{metricName}")
    public Result<MetricDefinitionResponse> getAdmin(@PathVariable String metricName) {
        roleAccessGuard.require(Permissions.METRIC_TEMPLATE_READ);
        String requestId = UUID.randomUUID().toString();
        return Result.success(requestId,
                MetricDefinitionResponse.fromAdmin(metricService.getEnabled(metricName)),
                null, null, Instant.now());
    }

    @PostMapping
    public Result<MetricDefinitionResponse> register(@Valid @RequestBody MetricDefinitionRequest request) {
        roleAccessGuard.require(Permissions.METRIC_WRITE);
        String requestId = UUID.randomUUID().toString();
        MetricDefinitionResponse response = MetricDefinitionResponse.fromAdmin(metricService.register(request));
        return Result.success(requestId, response, null, response.version(), Instant.now());
    }

    @PutMapping("/{metricName}")
    public Result<MetricDefinitionResponse> update(@PathVariable String metricName,
                                                   @Valid @RequestBody MetricDefinitionRequest request) {
        roleAccessGuard.require(Permissions.METRIC_WRITE);
        String requestId = UUID.randomUUID().toString();
        MetricDefinitionResponse response = MetricDefinitionResponse.fromAdmin(metricService.update(metricName, request));
        return Result.success(requestId, response, null, response.version(), Instant.now());
    }
}

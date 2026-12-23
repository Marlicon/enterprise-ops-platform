package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.dto.CreateEnterpriseRequest;
import com.enterpriseops.platform.entity.EnterpriseCustomer;
import com.enterpriseops.platform.security.BusinessAccessGuard;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.security.TenantContextResolver;
import com.enterpriseops.platform.service.EnterpriseCustomerService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/enterprises")
public class EnterpriseCustomerController {

    private final EnterpriseCustomerService service;
    private final RoleAccessGuard roleAccessGuard;
    private final BusinessAccessGuard accessGuard;
    private final TenantContextResolver contextResolver;

    public EnterpriseCustomerController(EnterpriseCustomerService service,
                                        RoleAccessGuard roleAccessGuard,
                                        BusinessAccessGuard accessGuard,
                                        TenantContextResolver contextResolver) {
        this.service = service;
        this.roleAccessGuard = roleAccessGuard;
        this.accessGuard = accessGuard;
        this.contextResolver = contextResolver;
    }

    @GetMapping
    public Result<PageResult<EnterpriseCustomer>> find(@RequestParam(required = false) String region,
                                                       @RequestParam(required = false) String status,
                                                       @RequestParam(defaultValue = "1") int page,
                                                       @RequestParam(defaultValue = "20") int pageSize) {
        validatePage(page, pageSize);
        return Result.success(UUID.randomUUID().toString(),
                service.find(region, status, page, pageSize, contextResolver.resolve()),
                null, null, Instant.now());
    }

    private void validatePage(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new com.enterpriseops.platform.service.GatewayException(
                    com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
    }

    @PostMapping
    public Result<EnterpriseCustomer> create(@Valid @RequestBody CreateEnterpriseRequest request) {
        roleAccessGuard.require(Permissions.ENTERPRISE_WRITE);
        return Result.success(UUID.randomUUID().toString(),
                service.create(request.enterpriseName(), request.creditCode(),
                        request.industry(), request.region()),
                null, null, Instant.now());
    }

    @GetMapping("/batch")
    public Result<java.util.List<EnterpriseCustomer>> findByIds(@RequestParam String ids) {
        java.util.List<Long> parsed = new java.util.ArrayList<>();
        for (String part : ids.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (!value.matches("\\d+")) {
                throw new com.enterpriseops.platform.service.GatewayException(
                        com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                        "ids must be a comma-separated list of numeric IDs");
            }
            parsed.add(Long.valueOf(value));
        }
        if (parsed.isEmpty() || parsed.size() > 100) {
            throw new com.enterpriseops.platform.service.GatewayException(
                    com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "batch size must be between 1 and 100");
        }
        return Result.success(UUID.randomUUID().toString(), service.findByIds(parsed),
                null, null, Instant.now());
    }

    @GetMapping("/{id}")
    public Result<EnterpriseCustomer> findById(@PathVariable Long id) {
        accessGuard.checkEnterprise(id);
        return Result.success(UUID.randomUUID().toString(), service.findById(id),
                null, null, Instant.now());
    }
}

package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.dto.CreateOrderRequest;
import com.enterpriseops.platform.entity.SalesOrder;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.SalesOrderService;
import com.enterpriseops.platform.security.BusinessAccessGuard;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.security.TenantContext;
import com.enterpriseops.platform.security.TenantContextResolver;
import jakarta.validation.Valid;
import java.util.Set;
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
@RequestMapping("/api/v1/orders")
public class SalesOrderController {

    private final SalesOrderService service;
    private final BusinessAccessGuard accessGuard;
    private final RoleAccessGuard roleAccessGuard;
    private final TenantContextResolver contextResolver;

    public SalesOrderController(SalesOrderService service,
                                BusinessAccessGuard accessGuard, RoleAccessGuard roleAccessGuard,
                                TenantContextResolver contextResolver) {
        this.service = service;
        this.accessGuard = accessGuard;
        this.roleAccessGuard = roleAccessGuard;
        this.contextResolver = contextResolver;
    }

    @GetMapping
    public Result<PageResult<SalesOrder>> find(
            @RequestParam(required = false) Long enterpriseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long managerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        validatePage(page, pageSize);
            accessGuard.checkEnterprise(enterpriseId);
        return Result.success(UUID.randomUUID().toString(),
                service.find(enterpriseId, status, managerId, page, pageSize),
                null, null, Instant.now());
    }

    /** 深分页专用：游标按有序主键推进；平台角色可用，避免企业角色跨租户读取。 */
    @GetMapping("/cursor")
    public Result<java.util.List<SalesOrder>> cursor(
            @RequestParam(defaultValue = "0") Long afterId,
            @RequestParam(defaultValue = "100") int limit) {
        roleAccessGuard.requireAnyRole(java.util.Set.of("OPS_ADMIN", "SERVICE_AGENT"));
        return Result.success(UUID.randomUUID().toString(), service.findCursor(afterId, limit),
                null, null, Instant.now());
    }

    @GetMapping("/{id}")
    public Result<SalesOrder> findById(@PathVariable Long id) {
        SalesOrder order = service.findById(id);
        accessGuard.checkEnterprise(order.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(), order,
                null, null, Instant.now());
    }

    @PostMapping
    public Result<SalesOrder> create(@Valid @RequestBody CreateOrderRequest request) {
        roleAccessGuard.require(Permissions.ORDER_CREATE);
        accessGuard.checkEnterprise(request.enterpriseId());
        TenantContext context = contextResolver.resolve();
        Long managerId = Long.valueOf(context.actorId());
        return Result.success(UUID.randomUUID().toString(),
                service.create(request.enterpriseId(), request.productId(), request.quantity(),
                        request.totalAmount(), request.campaignId(), managerId),
                null, null, Instant.now());
    }

    @PostMapping("/{id}/approve")
    public Result<SalesOrder> approve(@PathVariable Long id) {
        roleAccessGuard.require(Permissions.ORDER_APPROVE);
        SalesOrder order = service.findById(id);
        accessGuard.checkEnterprise(order.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(),
                service.approve(id), null, null, Instant.now());
    }

    @PostMapping("/{id}/reject")
    public Result<SalesOrder> reject(@PathVariable Long id) {
        roleAccessGuard.require(Permissions.ORDER_APPROVE);
        SalesOrder order = service.findById(id);
        accessGuard.checkEnterprise(order.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(),
                service.reject(id), null, null, Instant.now());
    }

    private void validatePage(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
    }
}

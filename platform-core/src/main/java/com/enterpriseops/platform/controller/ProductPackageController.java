package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.dto.CreateProductRequest;
import com.enterpriseops.platform.entity.ProductPackage;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.service.ProductPackageService;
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
@RequestMapping("/api/v1/products")
public class ProductPackageController {

    private final ProductPackageService service;
    private final RoleAccessGuard roleAccessGuard;

    public ProductPackageController(ProductPackageService service, RoleAccessGuard roleAccessGuard) {
        this.service = service;
        this.roleAccessGuard = roleAccessGuard;
    }

    @GetMapping
    public Result<PageResult<ProductPackage>> find(@RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "20") int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new com.enterpriseops.platform.service.GatewayException(
                    com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
        return Result.success(UUID.randomUUID().toString(), service.find(status, page, pageSize),
                null, null, Instant.now());
    }

    @PostMapping
    public Result<ProductPackage> create(@Valid @RequestBody CreateProductRequest request) {
        roleAccessGuard.require(Permissions.PRODUCT_WRITE);
        return Result.success(UUID.randomUUID().toString(),
                service.create(request.productCode(), request.productName(), request.description(),
                        request.billingCycle(), request.monthlyPrice(), request.targetCustomerType()),
                null, null, Instant.now());
    }

    @GetMapping("/{id}")
    public Result<ProductPackage> findById(@PathVariable Long id) {
        return Result.success(UUID.randomUUID().toString(), service.findById(id),
                null, null, Instant.now());
    }
}

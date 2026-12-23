package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.entity.ServiceContract;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.ServiceContractService;
import com.enterpriseops.platform.security.BusinessAccessGuard;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/contracts")
public class ServiceContractController {

    private final ServiceContractService service;
    private final BusinessAccessGuard accessGuard;

    public ServiceContractController(ServiceContractService service, BusinessAccessGuard accessGuard) {
        this.service = service;
        this.accessGuard = accessGuard;
    }

    @GetMapping
    public Result<PageResult<ServiceContract>> find(
            @RequestParam(required = false) Long enterpriseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long orderId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        validatePage(page, pageSize);
        accessGuard.checkEnterprise(enterpriseId);
        return Result.success(UUID.randomUUID().toString(),
                service.find(enterpriseId, status, orderId, page, pageSize),
                null, null, Instant.now());
    }

    @GetMapping("/{id}")
    public Result<ServiceContract> findById(@PathVariable Long id) {
        ServiceContract contract = service.findById(id);
        accessGuard.checkEnterprise(contract.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(), contract,
                null, null, Instant.now());
    }

    @GetMapping("/by-no/{contractNo}")
    public Result<ServiceContract> findByContractNo(@PathVariable String contractNo) {
        ServiceContract contract = service.findByContractNo(contractNo);
        accessGuard.checkEnterprise(contract.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(), contract,
                null, null, Instant.now());
    }

    private void validatePage(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
    }
}

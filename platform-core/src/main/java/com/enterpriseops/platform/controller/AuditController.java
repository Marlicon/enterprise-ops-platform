package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.QueryAudit;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/audits")
public class AuditController {

    private final AuditService auditService;
    private final RoleAccessGuard roleAccessGuard;

    public AuditController(AuditService auditService, RoleAccessGuard roleAccessGuard) {
        this.auditService = auditService;
        this.roleAccessGuard = roleAccessGuard;
    }

    @GetMapping
    public Result<PageResult<QueryAudit>> find(
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String requestId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        roleAccessGuard.require(Permissions.AUDIT_READ);
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new com.enterpriseops.platform.service.GatewayException(
                    com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
        return Result.success(UUID.randomUUID().toString(),
                auditService.find(tenantId, requestId, from, to, page, pageSize),
                null, null, Instant.now());
    }
}

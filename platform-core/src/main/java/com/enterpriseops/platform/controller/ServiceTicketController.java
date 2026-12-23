package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.dto.CreateTicketRequest;
import com.enterpriseops.platform.entity.ServiceTicket;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.ServiceTicketService;
import com.enterpriseops.platform.service.TicketIdempotencyService;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tickets")
public class ServiceTicketController {

    private final ServiceTicketService service;
    private final TicketIdempotencyService idempotencyService;
    private final BusinessAccessGuard accessGuard;
    private final RoleAccessGuard roleAccessGuard;
    private final TenantContextResolver contextResolver;

    public ServiceTicketController(ServiceTicketService service,
                                   TicketIdempotencyService idempotencyService,
                                   BusinessAccessGuard accessGuard,
                                   RoleAccessGuard roleAccessGuard,
                                   TenantContextResolver contextResolver) {
        this.service = service;
        this.idempotencyService = idempotencyService;
        this.accessGuard = accessGuard;
        this.roleAccessGuard = roleAccessGuard;
        this.contextResolver = contextResolver;
    }

    @GetMapping
    public Result<PageResult<ServiceTicket>> find(
            @RequestParam(required = false) Long enterpriseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        validatePage(page, pageSize);
        accessGuard.checkEnterprise(enterpriseId);
        return Result.success(UUID.randomUUID().toString(),
                service.find(enterpriseId, status, assigneeId, contractId, page, pageSize),
                null, null, Instant.now());
    }

    @GetMapping("/{id}")
    public Result<ServiceTicket> findById(@PathVariable Long id) {
        ServiceTicket ticket = service.findById(id);
        accessGuard.checkEnterprise(ticket.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(), ticket,
                null, null, Instant.now());
    }

    @PostMapping
    public Result<ServiceTicket> create(
            @Valid @RequestBody CreateTicketRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        roleAccessGuard.require(Permissions.TICKET_CREATE);
        TenantContext context = contextResolver.resolve();
        Long enterpriseId;
        if ("ENTERPRISE_ADMIN".equals(context.role())) {
            if (context.tenantId() == null) {
                throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.AUTHENTICATION_FAILED,
                        "enterprise admin session has no tenant");
            }
            enterpriseId = Long.valueOf(context.tenantId());
        } else {
            enterpriseId = request.enterpriseId();
        }
        accessGuard.checkEnterprise(enterpriseId);
        Long createdBy = Long.valueOf(context.actorId());
        String fingerprint = TicketIdempotencyService.fingerprint(enterpriseId, request);
        ServiceTicket ticket = idempotencyService.createIdempotent(
                createdBy,
                idempotencyKey,
                fingerprint,
                () -> service.create(enterpriseId, request.contractId(), request.title(),
                        request.description(), request.category(), request.priority(), createdBy));
        return Result.success(UUID.randomUUID().toString(),
                ticket, null, null, Instant.now());
    }

    @PostMapping("/{id}/transition")
    public Result<ServiceTicket> transition(@PathVariable Long id,
                                            @RequestParam String targetStatus) {
        roleAccessGuard.require(Permissions.TICKET_TRANSITION);
        ServiceTicket ticket = service.findById(id);
        accessGuard.checkEnterprise(ticket.getEnterpriseId());
        return Result.success(UUID.randomUUID().toString(),
                service.transition(id, targetStatus), null, null, Instant.now());
    }

    @PostMapping("/{id}/satisfaction")
    public Result<Void> satisfaction(@PathVariable Long id,
                                     @RequestParam int score,
                                     @RequestParam(required = false) String comment) {
        roleAccessGuard.require(Permissions.TICKET_RATE);
        ServiceTicket ticket = service.findById(id);
        accessGuard.checkEnterprise(ticket.getEnterpriseId());
        service.rate(id, score, comment);
        return Result.success(UUID.randomUUID().toString(), null, null, null, Instant.now());
    }

    private void validatePage(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "page must be >= 1 and pageSize must be between 1 and 100");
        }
    }
}

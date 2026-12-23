package com.enterpriseops.platform.gateway;

import com.enterpriseops.platform.audit.AuditService;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.entity.EnterpriseCustomer;
import com.enterpriseops.platform.entity.QueryAudit;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.service.EnterpriseCustomerService;
import com.enterpriseops.platform.service.GatewayException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 审计中心的展示增强视图：审计记录来自 gateway_db，企业名称在同进程内通过
 * {@link EnterpriseCustomerService} 批量补齐。
 *
 * <p>v4 单服务收口后不再经 OpenFeign 调 business-service：直接在本地批量取数，
 * 仍保持“展示增强失败不影响审计主链路”的降级语义——企业名称留空，审计列表照常返回。</p>
 */
@RestController
@RequestMapping("/api/v1/audit-views")
public class EnrichedAuditController {

    private final AuditService auditService;
    private final RoleAccessGuard roleAccessGuard;
    private final EnterpriseCustomerService enterpriseCustomerService;

    public EnrichedAuditController(AuditService auditService,
                                   RoleAccessGuard roleAccessGuard,
                                   EnterpriseCustomerService enterpriseCustomerService) {
        this.auditService = auditService;
        this.roleAccessGuard = roleAccessGuard;
        this.enterpriseCustomerService = enterpriseCustomerService;
    }

    @GetMapping("/enriched")
    public Result<PageResult<Map<String, Object>>> enriched(
            @RequestParam(required = false) String tenantId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        roleAccessGuard.requireRole("OPS_ADMIN");
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED, "invalid page or pageSize");
        }
        PageResult<QueryAudit> audits = auditService.find(tenantId, null, null, null, page, pageSize);
        // 先去重再批量取数：一页 20 条审计原本会产生最多 20 次逐条查询（N+1）。
        Set<Long> ids = new LinkedHashSet<>();
        for (QueryAudit audit : audits.items()) {
            String id = audit.getTenantId();
            if (id != null && !id.equals("platform") && id.matches("\\d+")) {
                ids.add(Long.valueOf(id));
            }
        }
        Map<String, String> names = resolveNames(ids);
        PageResult<Map<String, Object>> enriched = new PageResult<>(
                audits.items().stream().map(audit -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("requestId", audit.getRequestId());
                    row.put("tenantId", audit.getTenantId());
                    row.put("tenantName", names.get(audit.getTenantId()));
                    row.put("caller", audit.getCaller());
                    row.put("verdict", audit.getVerdict());
                    row.put("blockedReason", audit.getBlockedReason());
                    row.put("createdAt", audit.getCreatedAt());
                    return row;
                }).toList(), audits.total(), audits.page(), audits.pageSize());
        return Result.success(UUID.randomUUID().toString(), enriched, null, null, Instant.now());
    }

    private Map<String, String> resolveNames(Set<Long> ids) {
        Map<String, String> names = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        for (Long id : ids) {
            names.put(String.valueOf(id), null);
        }
        try {
            List<EnterpriseCustomer> customers = enterpriseCustomerService.findByIds(List.copyOf(ids));
            for (EnterpriseCustomer customer : customers) {
                names.put(String.valueOf(customer.getId()), customer.getEnterpriseName());
            }
        } catch (Exception exception) {
            // 展示增强不能影响审计主链路：企业名称留空。
        }
        return names;
    }
}

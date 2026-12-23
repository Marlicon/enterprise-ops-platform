package com.enterpriseops.platform.security;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 统一校验业务接口的企业数据范围。
 *
 * <p>企业用户必须带自己的 enterpriseId，平台角色可以跨企业运营。</p>
 */
@Component
public class BusinessAccessGuard {

    private final TenantContextResolver contextResolver;
    private final JdbcTemplate jdbcTemplate;

    public BusinessAccessGuard(TenantContextResolver contextResolver, JdbcTemplate jdbcTemplate) {
        this.contextResolver = contextResolver;
        this.jdbcTemplate = jdbcTemplate;
    }

    public void checkEnterprise(Long requestedEnterpriseId) {
        TenantContext context = contextResolver.resolve();
        String scopeRole = context.scopeRole();
        if (Roles.OPS_ADMIN.equals(scopeRole) || Roles.SERVICE_AGENT.equals(scopeRole)) {
            return;
        }
        if (Roles.CUSTOMER_MANAGER.equals(scopeRole)) {
            if (requestedEnterpriseId == null || !isAssigned(context.actorId(), requestedEnterpriseId)) {
                throw new GatewayException(ErrorCode.ACCESS_DENIED,
                        "enterprise is not assigned to current customer manager");
            }
            return;
        }
        if (requestedEnterpriseId == null
                || !context.tenantId().equals(requestedEnterpriseId.toString())) {
            throw new GatewayException(ErrorCode.ACCESS_DENIED,
                    "enterprise data is outside current user scope");
        }
    }

    private boolean isAssigned(String actorId, Long enterpriseId) {
        if (actorId == null || !actorId.matches("\\d+")) {
            return false;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM customer_manager_assignment WHERE manager_id = ? AND enterprise_id = ?",
                Integer.class, Long.valueOf(actorId), enterpriseId);
        return count != null && count > 0;
    }
}

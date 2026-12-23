package com.enterpriseops.platform.security;

import java.util.Collection;
import java.util.List;

/**
 * 当前请求的租户信息。
 *
 * <p>在真实请求中，这些值应由认证组件从登录令牌中建立，
 * 而不是由客户端直接提交。</p>
 *
 * <p>{@code roles} 是服务端 Token Session 中的完整角色集合：动作权限按并集判定，
 * 数据作用域按最严格角色判定，二者不可混用。</p>
 */
public record TenantContext(String tenantId, String role, String actorId, List<String> roles,
                            String callerType) {

    public TenantContext(String tenantId, String role) {
        this(tenantId, role, null, List.of(role), "human");
    }

    public TenantContext(String tenantId, String role, String actorId) {
        this(tenantId, role, actorId, List.of(role), "human");
    }

    public TenantContext(String tenantId, String role, String actorId, Collection<String> roles) {
        this(tenantId, role, actorId, roles == null ? List.of() : List.copyOf(roles), "human");
    }

    /** 数据作用域应使用的角色：多角色取最严格，避免用主角色放大可见范围。 */
    public String scopeRole() {
        return Roles.mostRestrictive(roles == null || roles.isEmpty() ? List.of(role) : roles);
    }

    /** 审计 caller 字段：区分 human / service 主体，并保留角色与账号 ID 供追溯。 */
    public String auditCaller() {
        String type = callerType == null || callerType.isBlank() ? "human" : callerType;
        return type + ":" + role + ":" + (actorId == null ? "-" : actorId);
    }
}

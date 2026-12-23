package com.enterpriseops.platform.security;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.Set;

/**
 * 校验需要平台角色的管理接口。
 *
 * <p>角色保存在服务端 Token Session 中，调用方不能通过请求参数伪造角色。</p>
 */
@Component
public class RoleAccessGuard {

    /** 按权限点校验：角色集合来自 {@link Permissions} 单一数据源；未定义权限点 fail-closed。 */
    public void require(String permission) {
        requireAnyRole(Permissions.allowedRoles(permission));
    }

    public void requireRole(String requiredRole) {
        requireAnyRole(Set.of(requiredRole));
    }

    public void requireAnyRole(Set<String> requiredRoles) {
        StpUtil.checkLogin();
        SaSession tokenSession = StpUtil.getTokenSession();
        Object roles = tokenSession == null ? null : tokenSession.get("roles");
        Object role = tokenSession == null ? null : tokenSession.get("role");
        boolean allowed = requiredRoles.contains(String.valueOf(role));
        if (roles instanceof Collection<?> collection) {
            allowed = collection.stream().map(String::valueOf).anyMatch(requiredRoles::contains);
        }
        if (!allowed) {
            throw new GatewayException(ErrorCode.ACCESS_DENIED,
                    "current role is not allowed to access this resource");
        }
    }
}

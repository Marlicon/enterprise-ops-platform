package com.enterpriseops.platform.security;

import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.session.SaSession;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * 从 Sa-Token 登录上下文解析租户和角色。
 *
 * <p>不接受请求体或普通请求参数中的 tenantId，避免调用方伪造租户身份。</p>
 */
@Component
public class TenantContextResolver {

    private static final Logger log = LoggerFactory.getLogger(TenantContextResolver.class);

    public TenantContext resolve() {
        try {
            log.debug("resolving Sa-Token context: tokenPresent={}, loggedIn={}",
                    StpUtil.getTokenValue() != null, StpUtil.isLogin());
            StpUtil.checkLogin();
            SaSession tokenSession = StpUtil.getTokenSession();
            String tenantId = asString(tokenSession.get("tenantId"));
            String role = asString(tokenSession.get("role"));
            List<String> roles = readRoles(tokenSession.get("roles"));
            String actorId = StpUtil.getLoginIdAsString();
            String callerType = normalizeCallerType(tokenSession.get("callerType"));
            log.debug("resolved Sa-Token context: tenantPresent={}, role={}, roles={}, callerType={}",
                    tenantId != null && !tenantId.isBlank(), role, roles, callerType);
            if (role == null || role.isBlank()) {
                throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED,
                        "authenticated session has no role");
            }
            if (roles.isEmpty()) {
                roles = List.of(role);
            }
            // 未登记角色不参与鉴权，直接拒绝，避免新增角色默认获得数据访问权。
            if (roles.stream().anyMatch(registered -> !Roles.KNOWN.contains(registered))) {
                throw new GatewayException(ErrorCode.ACCESS_DENIED,
                        "session contains an unregistered role");
            }
            if ((tenantId == null || tenantId.isBlank())
                    && roles.stream().noneMatch(Roles.PLATFORM::contains)) {
                throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED,
                        "authenticated session has no tenant");
            }
            return new TenantContext(tenantId, role, actorId, roles, callerType);
        } catch (GatewayException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED,
                    "authentication context is unavailable", exception);
        }
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    /** 调用方类型只允许 human / service；未知值按 human 之外的值处理会导致审计口径失真，直接拒绝。 */
    private String normalizeCallerType(Object value) {
        if (value == null) {
            return "human"; // 兼容已有会话
        }
        String normalized = value.toString().toLowerCase(Locale.ROOT);
        if (!"human".equals(normalized) && !"service".equals(normalized)) {
            throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED,
                    "session contains an unknown callerType");
        }
        return normalized;
    }

    private List<String> readRoles(Object value) {
        if (!(value instanceof Collection<?> collection)) {
            return List.of();
        }
        List<String> roles = new ArrayList<>();
        for (Object item : collection) {
            if (item == null) {
                continue;
            }
            String normalized = item.toString().toUpperCase(Locale.ROOT);
            if (!roles.contains(normalized)) {
                roles.add(normalized);
            }
        }
        return roles;
    }
}

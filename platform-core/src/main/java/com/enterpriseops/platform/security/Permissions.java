package com.enterpriseops.platform.security;

import java.util.Set;

/**
 * 权限点单一数据源：每个受保护操作允许的角色集合只在此定义一处。
 *
 * <p>Controller 通过 {@link RoleAccessGuard#require(String)} 引用权限点，避免角色集合
 * 以字符串形式散落在各处；越权矩阵测试直接遍历本表生成正 / 负用例。</p>
 */
public final class Permissions {

    public static final String METRIC_READ = "metric:read";
    public static final String METRIC_WRITE = "metric:write";
    public static final String METRIC_TEMPLATE_READ = "metric:template:read";
    public static final String ANALYTICS_READ = "analytics:read";
    public static final String AUDIT_READ = "audit:read";
    public static final String ENTERPRISE_WRITE = "enterprise:write";
    public static final String PRODUCT_WRITE = "product:write";
    public static final String ORDER_CREATE = "order:create";
    public static final String ORDER_APPROVE = "order:approve";
    public static final String TICKET_CREATE = "ticket:create";
    public static final String TICKET_ASSIGN = "ticket:assign";
    public static final String TICKET_TRANSITION = "ticket:transition";
    public static final String TICKET_RATE = "ticket:rate";
    public static final String USER_MANAGE = "user:manage";
    /** M6：项目二 Text2SQL 受限只读 SQL 接口；V1 仅平台运营角色（OPS_ADMIN）。 */
    public static final String SQL_QUERY_READ = "sql:query:read";

    private static final java.util.Map<String, Set<String>> MATRIX = java.util.Map.ofEntries(
            java.util.Map.entry(METRIC_READ, Set.of(
                    Roles.OPS_ADMIN, Roles.CUSTOMER_MANAGER, Roles.ENTERPRISE_ADMIN,
                    Roles.ENTERPRISE_USER, Roles.SERVICE_AGENT, Roles.SERVICE_ACCOUNT,
                    Roles.AGENT_READER)),
            java.util.Map.entry(METRIC_WRITE, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(METRIC_TEMPLATE_READ, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(ANALYTICS_READ, Set.of(
                    Roles.OPS_ADMIN, Roles.CUSTOMER_MANAGER, Roles.ENTERPRISE_ADMIN,
                    Roles.ENTERPRISE_USER, Roles.SERVICE_AGENT, Roles.SERVICE_ACCOUNT,
                    Roles.AGENT_READER)),
            java.util.Map.entry(AUDIT_READ, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(ENTERPRISE_WRITE, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(PRODUCT_WRITE, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(ORDER_CREATE, Set.of(Roles.OPS_ADMIN, Roles.CUSTOMER_MANAGER)),
            java.util.Map.entry(ORDER_APPROVE, Set.of(Roles.OPS_ADMIN)),
            java.util.Map.entry(TICKET_CREATE, Set.of(
                    Roles.OPS_ADMIN, Roles.ENTERPRISE_ADMIN, Roles.SERVICE_AGENT,
                    Roles.AGENT_WRITER)),
            java.util.Map.entry(TICKET_ASSIGN, Set.of(Roles.OPS_ADMIN, Roles.SERVICE_AGENT)),
            java.util.Map.entry(TICKET_TRANSITION, Set.of(Roles.OPS_ADMIN, Roles.SERVICE_AGENT)),
            java.util.Map.entry(TICKET_RATE, Set.of(Roles.OPS_ADMIN, Roles.ENTERPRISE_ADMIN, Roles.ENTERPRISE_USER)),
            java.util.Map.entry(USER_MANAGE, Set.of(Roles.OPS_ADMIN))
            , java.util.Map.entry(SQL_QUERY_READ, Set.of(Roles.OPS_ADMIN))
    );

    /** 返回允许该权限点的角色集合；未定义权限点返回空集（fail-closed）。 */
    public static Set<String> allowedRoles(String permission) {
        return MATRIX.getOrDefault(permission, Set.of());
    }

    /** 供越权矩阵测试遍历全部权限点。 */
    public static Set<String> allPermissions() {
        return MATRIX.keySet();
    }

    private Permissions() {
    }
}

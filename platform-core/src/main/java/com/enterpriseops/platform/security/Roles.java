package com.enterpriseops.platform.security;

import java.util.List;
import java.util.Set;

/** 角色码常量与作用域严格度。所有角色判定必须引用这里，禁止散落字符串字面量。 */
public final class Roles {

    public static final String OPS_ADMIN = "OPS_ADMIN";
    public static final String CUSTOMER_MANAGER = "CUSTOMER_MANAGER";
    public static final String ENTERPRISE_ADMIN = "ENTERPRISE_ADMIN";
    public static final String ENTERPRISE_USER = "ENTERPRISE_USER";
    public static final String SERVICE_AGENT = "SERVICE_AGENT";
    /** 服务间调用凭证使用的角色：只具备读取能力，数据范围按所属企业收窄。 */
    public static final String SERVICE_ACCOUNT = "SERVICE_ACCOUNT";
    /** Agent 后台只读服务凭证：可读指标与租户内业务数据，不持有写权限。 */
    public static final String AGENT_READER = "AGENT_READER";
    /** Agent 后台写入服务凭证：只允许在审批后的工单落库路径使用。 */
    public static final String AGENT_WRITER = "AGENT_WRITER";

    /** 已知角色全集；未登记角色一律拒绝，不走隐式兜底。 */
    public static final Set<String> KNOWN = Set.of(
            OPS_ADMIN, CUSTOMER_MANAGER, ENTERPRISE_ADMIN, ENTERPRISE_USER, SERVICE_AGENT,
            SERVICE_ACCOUNT, AGENT_READER, AGENT_WRITER);

    /** 平台角色：tenantId 可以为 "platform"，不受企业租户约束。 */
    public static final Set<String> PLATFORM = Set.of(OPS_ADMIN, CUSTOMER_MANAGER, SERVICE_AGENT);

    /**
     * 作用域严格度：数字越大越严格（可见数据范围越小）。
     * 全局 > 客户经理分配范围 > 企业范围。多角色用户取最严格者作为数据作用域。
     */
    public static int strictness(String role) {
        if (OPS_ADMIN.equals(role) || SERVICE_AGENT.equals(role)) {
            return 0;
        }
        if (CUSTOMER_MANAGER.equals(role)) {
            return 1;
        }
        if (ENTERPRISE_ADMIN.equals(role) || ENTERPRISE_USER.equals(role)
                || SERVICE_ACCOUNT.equals(role) || AGENT_READER.equals(role)
                || AGENT_WRITER.equals(role)) {
            return 2;
        }
        // 未登记角色按最严格处理，fail-closed。
        return 3;
    }

    /** 从完整角色集合中选出数据作用域最严格的一个。 */
    public static String mostRestrictive(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return OPS_ADMIN; // 调用方应已确保非空；这里给最宽松值以便后续鉴权显式拒绝。
        }
        String selected = roles.get(0);
        for (String role : roles) {
            if (strictness(role) > strictness(selected)) {
                selected = role;
            }
        }
        return selected;
    }

    /** 服务凭证与 Agent 服务角色都应在审计 caller 中标记为 service。 */
    public static boolean isServiceRole(String role) {
        return SERVICE_ACCOUNT.equals(role)
                || AGENT_READER.equals(role)
                || AGENT_WRITER.equals(role);
    }

    private Roles() {
    }
}

package com.enterpriseops.platform.service;

import java.util.Set;

/**
 * 订单状态和允许的业务动作集中定义，避免状态字符串散落在服务方法中。
 */
public enum SalesOrderStatus {
    PENDING_APPROVAL,
    APPROVED,
    REJECTED;

    public static boolean canApprove(String status) {
        return PENDING_APPROVAL.name().equals(status);
    }

    public static boolean canReject(String status) {
        return PENDING_APPROVAL.name().equals(status);
    }
}

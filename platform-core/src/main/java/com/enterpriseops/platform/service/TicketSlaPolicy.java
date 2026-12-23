package com.enterpriseops.platform.service;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 工单 SLA 截止时间的唯一计算入口。
 *
 * <p>由后端按优先级计算，不接受前端传入，避免建单时绕过 SLA。</p>
 */
public final class TicketSlaPolicy {

    private static final Map<String, Integer> HOURS = Map.of(
            "URGENT", 4,
            "HIGH", 8,
            "NORMAL", 24,
            "LOW", 72);

    private TicketSlaPolicy() {
    }

    public static boolean isSupported(String priority) {
        return priority != null && HOURS.containsKey(priority);
    }

    public static LocalDateTime deadline(String priority, LocalDateTime createdAt) {
        Integer hours = priority == null ? null : HOURS.get(priority);
        if (hours == null) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "unsupported ticket priority: " + priority);
        }
        return createdAt.plusHours(hours);
    }
}

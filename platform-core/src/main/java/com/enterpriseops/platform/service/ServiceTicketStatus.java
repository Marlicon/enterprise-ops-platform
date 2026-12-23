package com.enterpriseops.platform.service;

import java.util.Map;
import java.util.Set;

/**
 * 工单状态机：只允许相邻状态流转，禁止跨状态跳转。
 */
public enum ServiceTicketStatus {
    OPEN,
    IN_PROGRESS,
    RESOLVED,
    CLOSED;

    private static final Map<ServiceTicketStatus, Set<ServiceTicketStatus>> TRANSITIONS = Map.of(
            OPEN, Set.of(IN_PROGRESS),
            IN_PROGRESS, Set.of(RESOLVED),
            RESOLVED, Set.of(CLOSED),
            CLOSED, Set.of());

    public static boolean canTransition(String current, String target) {
        if (current == null || target == null) {
            return false;
        }
        try {
            return TRANSITIONS.getOrDefault(valueOf(current), Set.of())
                    .contains(valueOf(target));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}

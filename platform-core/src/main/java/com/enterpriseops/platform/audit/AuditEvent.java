package com.enterpriseops.platform.audit;

public record AuditEvent(
        String requestId,
        String tenantId,
        String caller,
        Long metricId,
        String sqlExecuted,
        String candidateSql,
        String verdict,
        String blockedReason,
        long scanRows,
        long costMs,
        String snapshotId
) {
}

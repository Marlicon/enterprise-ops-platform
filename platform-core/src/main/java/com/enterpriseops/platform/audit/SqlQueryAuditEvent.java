package com.enterpriseops.platform.audit;

/**
 * sql-query 专用审计事件（gateway_db.sql_query_audit）。
 *
 * <p>覆盖 Text2SQL 接口边界 §5 要求：queryId、用户/角色、请求 ID、原始/规范化 SQL、
 * 命中表、返回行数、truncated、耗时、状态与错误 reason；失败也落一行可查记录。</p>
 */
public record SqlQueryAuditEvent(
        String queryId,
        String requestId,
        String tenantId,
        String caller,
        String role,
        String actorId,
        String rawSql,
        String normalizedSql,
        String tablesHit,
        Integer rowCount,
        Boolean truncated,
        Long executionMs,
        String status,
        String errorReason,
        String errorMessage
) {
}

package com.enterpriseops.platform.gateway.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import com.enterpriseops.platform.audit.AuditEvent;
import com.enterpriseops.platform.entity.QueryAudit;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AuditMapper {

    @Insert("""
            INSERT INTO query_audit
                (request_id, tenant_id, caller, metric_id, sql_executed, candidate_sql,
                 verdict, blocked_reason, scan_rows, cost_ms, snapshot_id)
            VALUES
                (#{requestId}, #{tenantId}, #{caller}, #{metricId}, #{sqlExecuted}, #{candidateSql},
                 #{verdict}, #{blockedReason}, #{scanRows}, #{costMs}, #{snapshotId})
            ON DUPLICATE KEY UPDATE
                verdict = VALUES(verdict),
                blocked_reason = VALUES(blocked_reason),
                scan_rows = VALUES(scan_rows),
                cost_ms = VALUES(cost_ms)
            """)
    void insert(AuditEvent event);

    @Select("""
            <script>
            SELECT request_id, tenant_id, caller, metric_id, sql_executed, candidate_sql,
                   verdict, blocked_reason, scan_rows, cost_ms, snapshot_id, created_at
            FROM query_audit
            WHERE (#{tenantId} IS NULL OR tenant_id = #{tenantId})
              AND (#{requestId} IS NULL OR request_id = #{requestId})
              AND (#{from} IS NULL OR created_at &gt;= #{from})
              AND (#{to} IS NULL OR created_at &lt;= #{to})
            ORDER BY created_at DESC
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    @Results({
            @Result(property = "requestId", column = "request_id"),
            @Result(property = "tenantId", column = "tenant_id"),
            @Result(property = "caller", column = "caller"),
            @Result(property = "metricId", column = "metric_id"),
            @Result(property = "sqlExecuted", column = "sql_executed"),
            @Result(property = "candidateSql", column = "candidate_sql"),
            @Result(property = "blockedReason", column = "blocked_reason"),
            @Result(property = "scanRows", column = "scan_rows"),
            @Result(property = "costMs", column = "cost_ms"),
            @Result(property = "snapshotId", column = "snapshot_id"),
            @Result(property = "createdAt", column = "created_at")
    })
    List<QueryAudit> find(String tenantId, String requestId, LocalDateTime from, LocalDateTime to,
                          int pageSize, int offset);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM query_audit
            WHERE (#{tenantId} IS NULL OR tenant_id = #{tenantId})
              AND (#{requestId} IS NULL OR request_id = #{requestId})
              AND (#{from} IS NULL OR created_at &gt;= #{from})
              AND (#{to} IS NULL OR created_at &lt;= #{to})
            </script>
            """)
    long count(String tenantId, String requestId, LocalDateTime from, LocalDateTime to);
}

package com.enterpriseops.platform.gateway.mapper;

import com.enterpriseops.platform.audit.SqlQueryAuditEvent;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/** sql-query 审计写入（gateway_db.sql_query_audit，走 gatewaySqlSessionFactory）。 */
@Mapper
public interface SqlQueryAuditMapper {

    @Insert("""
            INSERT INTO sql_query_audit
                (query_id, request_id, tenant_id, caller, role, actor_id, raw_sql, normalized_sql,
                 tables_hit, row_count, truncated, execution_ms, status, error_reason, error_message)
            VALUES
                (#{queryId}, #{requestId}, #{tenantId}, #{caller}, #{role}, #{actorId}, #{rawSql}, #{normalizedSql},
                 #{tablesHit}, #{rowCount}, #{truncated}, #{executionMs}, #{status}, #{errorReason}, #{errorMessage})
            """)
    void insert(SqlQueryAuditEvent event);
}

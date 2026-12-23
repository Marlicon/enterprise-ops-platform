package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.SqlQueryAuditEvent;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.SqlQueryException;
import com.enterpriseops.platform.common.SqlQueryReason;
import com.enterpriseops.platform.dto.SqlQueryResponse;
import com.enterpriseops.platform.security.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** M6 sql-query 服务：限流 → 校验 → 成本闸门 → 只读执行 → truncated → 审计（成功/失败）。 */
class SqlQueryServiceTest {

    private static final String DOC_SQL = "SELECT e.region, COUNT(*) AS ticket_count FROM service_ticket t "
            + "JOIN enterprise_customer e ON e.id = t.enterprise_id "
            + "WHERE t.created_at >= '2026-01-01' AND t.created_at < '2026-10-01' "
            + "GROUP BY e.region ORDER BY ticket_count DESC";

    private final QueryCostGate costGate = mock(QueryCostGate.class);
    private final QueryRateLimiter rateLimiter = mock(QueryRateLimiter.class);
    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final SqlQueryAuditService auditService = mock(SqlQueryAuditService.class);
    private final SqlQueryWhitelist whitelist = new SqlQueryWhitelist();
    private SqlQueryService service;
    private final TenantContext context = new TenantContext("platform", "OPS_ADMIN", "101",
            List.of("OPS_ADMIN"), "human");

    @BeforeEach
    void setUp() {
        service = new SqlQueryService(new SqlQueryValidator(whitelist), costGate, rateLimiter,
                jdbcTemplate, auditService, whitelist, new ObjectMapper());
        when(costGate.check(anyString(), any(MapSqlParameterSource.class))).thenReturn(1L);
    }

    private String json(String sql, Integer limit) {
        String escaped = sql.replace("\\", "\\\\").replace("\"", "\\\"");
        return limit == null ? "{\"sql\":\"" + escaped + "\"}"
                : "{\"sql\":\"" + escaped + "\",\"limit\":" + limit + "}";
    }

    private SqlQueryAuditEvent lastAudit() {
        ArgumentCaptor<SqlQueryAuditEvent> captor = ArgumentCaptor.forClass(SqlQueryAuditEvent.class);
        verify(auditService).record(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private void stubRows(List<String> columnTypes, List<List<Object>> rows) throws Exception {
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(columnTypes.size());
        for (int i = 0; i < columnTypes.size(); i++) {
            when(metadata.getColumnTypeName(i + 1)).thenReturn(columnTypes.get(i));
        }
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metadata);
        AtomicInteger cursor = new AtomicInteger(-1);
        when(resultSet.next()).thenAnswer(invocation -> cursor.incrementAndGet() < rows.size());
        when(resultSet.getObject(anyInt())).thenAnswer(invocation -> {
            int column = invocation.getArgument(0);
            return rows.get(cursor.get()).get(column - 1);
        });
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any()))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<Void> extractor = invocation.getArgument(1);
                    return extractor.extractData(resultSet);
                });
    }

    @Test
    void successReturnsContractResponseAndAuditsPass() throws Exception {
        stubRows(List.of("VARCHAR", "BIGINT"),
                List.of(List.of("华东", 152L), List.of("华南", 129L)));

        SqlQueryResponse response = service.execute(json(DOC_SQL, null), context, "t2s-test-1", "req-1");

        assertEquals("t2s-test-1", response.queryId());
        assertEquals(List.of(new SqlQueryResponse.ColumnInfo("region", "VARCHAR"),
                new SqlQueryResponse.ColumnInfo("ticket_count", "BIGINT")), response.columns());
        assertEquals(List.of(List.of("华东", 152L), List.of("华南", 129L)), response.rows());
        assertEquals(2, response.rowCount());
        assertFalse(response.truncated());
        assertEquals("sentinelops_data_v2", response.datasetVersion());
        assertEquals("2026-09-30", response.dataAsOf());
        assertTrue(response.normalizedSql().endsWith("LIMIT 101"), response.normalizedSql());
        assertTrue(response.executionMs() >= 0);

        verify(rateLimiter).check("actor:OPS_ADMIN:101");
        verify(costGate).check(eq(response.normalizedSql()), any(MapSqlParameterSource.class));
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("PASS", audit.status());
        assertNull(audit.errorReason());
        assertEquals("service_ticket,enterprise_customer", audit.tablesHit());
        assertEquals(2, audit.rowCount());
        assertEquals(false, audit.truncated());
        assertEquals("human:OPS_ADMIN:101", audit.caller());
        assertEquals("OPS_ADMIN", audit.role());
        assertEquals("101", audit.actorId());
        assertEquals("platform", audit.tenantId());
        assertEquals("req-1", audit.requestId());
        assertEquals(DOC_SQL, audit.rawSql());
        assertEquals(response.normalizedSql(), audit.normalizedSql());
    }

    @Test
    void forgedIdentityFieldsInBodyAreIgnored() throws Exception {
        stubRows(List.of("VARCHAR", "BIGINT"), List.of(List.of("华东", 1L)));
        String body = "{\"sql\":\"" + DOC_SQL.replace("\"", "\\\"") + "\",\"limit\":5,"
                + "\"tenantId\":\"999\",\"tenant_id\":\"999\",\"role\":\"ENTERPRISE_ADMIN\","
                + "\"userId\":\"999\",\"datasetVersion\":\"evil_v9\"}";

        SqlQueryResponse response = service.execute(body, context, "t2s-test-2", "req-2");

        assertEquals("sentinelops_data_v2", response.datasetVersion());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("platform", audit.tenantId());
        assertEquals("OPS_ADMIN", audit.role());
        assertEquals("101", audit.actorId());
        // 请求体里伪造的 limit=5 生效于合法字段 limit，SQL 被补为 6（多取一行）
        assertTrue(response.normalizedSql().endsWith("LIMIT 6"));
    }

    @Test
    void truncatesWhenMoreRowsThanEffectiveLimitAndKeepsColumns() throws Exception {
        stubRows(List.of("BIGINT", "VARCHAR"),
                List.of(List.of(1L, "a"), List.of(2L, "b"), List.of(3L, "c")));

        SqlQueryResponse response = service.execute(
                json("SELECT id, order_no FROM sales_order ORDER BY id", 2), context, "t2s-test-3", "req-3");

        assertEquals(2, response.rowCount());
        assertTrue(response.truncated());
        assertEquals(List.of(List.of(1L, "a"), List.of(2L, "b")), response.rows());
        assertTrue(response.normalizedSql().endsWith("LIMIT 3"), response.normalizedSql());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals(true, audit.truncated());
        assertEquals(2, audit.rowCount());
        assertEquals("sales_order", audit.tablesHit());
    }

    @Test
    void sqlOwnSmallerLimitIsKeptAndDetectedAsTruncated() throws Exception {
        stubRows(List.of("BIGINT"), List.of(List.of(1L), List.of(2L)));

        SqlQueryResponse response = service.execute(
                json("SELECT id FROM sales_order ORDER BY id LIMIT 1", 100), context, "t2s-test-4", "req-4");

        assertEquals(1, response.rowCount());
        assertTrue(response.truncated());
        assertTrue(response.normalizedSql().endsWith("LIMIT 2"), response.normalizedSql());
    }

    @Test
    void zeroRowsStillReturnsColumnMetadata() throws Exception {
        stubRows(List.of("VARCHAR", "BIGINT"), List.of());

        SqlQueryResponse response = service.execute(json(DOC_SQL, 10), context, "t2s-test-5", "req-5");

        assertEquals(0, response.rowCount());
        assertFalse(response.truncated());
        assertEquals(2, response.columns().size());
        assertEquals("VARCHAR", response.columns().get(0).type());
        assertEquals("BIGINT", response.columns().get(1).type());
        assertEquals(List.of(), response.rows());
    }

    @Test
    void malformedOrEmptyBodyIsSqlEmptyAndAuditedWithoutCallingGateOrDb() {
        SqlQueryException malformed = assertThrows(SqlQueryException.class,
                () -> service.execute("{not-json", context, "t2s-test-6", "req-6"));
        assertEquals(SqlQueryReason.SQL_EMPTY, malformed.reason());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("REJECTED", audit.status());
        assertEquals("SQL_EMPTY", audit.errorReason());
        verify(rateLimiter, never()).check(anyString());
        verify(costGate, never()).check(anyString(), any());
        verify(jdbcTemplate, never()).query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any());
    }

    @Test
    void forbiddenSqlIsRejectedBeforeCostGateWithAudit() {
        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT * FROM sales_order", null), context, "t2s-test-7", "req-7"));

        assertEquals(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED, error.reason());
        verify(rateLimiter).check("actor:OPS_ADMIN:101");
        verify(costGate, never()).check(anyString(), any());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("REJECTED", audit.status());
        assertEquals("SQL_SELECT_STAR_NOT_ALLOWED", audit.errorReason());
        assertEquals("SELECT * FROM sales_order", audit.rawSql());
        assertNull(audit.normalizedSql());
        assertNull(audit.tablesHit());
    }

    @Test
    void invalidLimitIsRejected() {
        SqlQueryException zero = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", 0), context, "t2s-test-8", "req-8"));
        assertEquals(SqlQueryReason.SQL_LIMIT_INVALID, zero.reason());

        SqlQueryException tooBig = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", 201), context, "t2s-test-8b", "req-8"));
        assertEquals(SqlQueryReason.SQL_LIMIT_INVALID, tooBig.reason());

        SqlQueryException text = assertThrows(SqlQueryException.class,
                () -> service.execute("{\"sql\":\"SELECT id FROM sales_order\",\"limit\":\"abc\"}",
                        context, "t2s-test-8c", "req-8"));
        assertEquals(SqlQueryReason.SQL_LIMIT_INVALID, text.reason());

        verify(costGate, never()).check(anyString(), any());
    }

    @Test
    void sharedRateLimiterExhaustionMapsToSqlRateLimited() {
        doThrow(new GatewayException(ErrorCode.RATE_LIMITED, "query rate limit exceeded"))
                .when(rateLimiter).check("actor:OPS_ADMIN:101");

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-9", "req-9"));

        assertEquals(SqlQueryReason.SQL_RATE_LIMITED, error.reason());
        verify(costGate, never()).check(anyString(), any());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("REJECTED", audit.status());
        assertEquals("SQL_RATE_LIMITED", audit.errorReason());
    }

    @Test
    void costGateRejectionMapsToSqlCostRejected() {
        when(costGate.check(anyString(), any(MapSqlParameterSource.class)))
                .thenThrow(new GatewayException(ErrorCode.COST_GATE_REJECTED,
                        "estimated scan rows exceed configured limit: 999999"));

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-10", "req-10"));

        assertEquals(SqlQueryReason.SQL_COST_REJECTED, error.reason());
        assertTrue(error.detail().contains("estimated scan rows"));
        verify(jdbcTemplate, never()).query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any());
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("REJECTED", audit.status());
        assertEquals("SQL_COST_REJECTED", audit.errorReason());
        assertEquals("sales_order", audit.tablesHit());
        assertTrue(audit.normalizedSql().endsWith("LIMIT 101"));
    }

    @Test
    void sqlTimeoutMapsToSqlTimeoutAndAuditsTimeout() {
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any()))
                .thenThrow(new QueryTimeoutException("statement cancelled"));

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-11", "req-11"));

        assertEquals(SqlQueryReason.SQL_TIMEOUT, error.reason());
        assertEquals("query execution timed out; narrow the query or add filters", error.detail());
        assertFalse(error.detail().contains("statement cancelled"));
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("TIMEOUT", audit.status());
        assertEquals("SQL_TIMEOUT", audit.errorReason());
    }

    @Test
    void executionFailuresDoNotLeakInternalDatabaseDetails() {
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any()))
                .thenThrow(new DataIntegrityViolationException("Table 'business_db.secret_internal' doesn't exist"));

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-12", "req-12"));

        assertEquals(SqlQueryReason.SQL_EXECUTION_ERROR, error.reason());
        assertEquals("query execution failed", error.detail());
        assertFalse(error.detail().contains("secret_internal"));
        SqlQueryAuditEvent audit = lastAudit();
        assertEquals("FAILED", audit.status());
        assertEquals("SQL_EXECUTION_ERROR", audit.errorReason());
        assertFalse(audit.errorMessage().contains("secret_internal"));
    }

    @Test
    void connectionFailureMapsToSqlUnavailable() {
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any()))
                .thenThrow(new DataAccessResourceFailureException("connection refused"));

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-13", "req-13"));

        assertEquals(SqlQueryReason.SQL_UNAVAILABLE, error.reason());
        assertEquals("FAILED", lastAudit().status());
    }

    @Test
    void timeoutExceptionFromCostGateMapsToSqlTimeout() {
        when(costGate.check(anyString(), any(MapSqlParameterSource.class)))
                .thenThrow(new QueryTimeoutException("EXPLAIN timed out"));

        SqlQueryException error = assertThrows(SqlQueryException.class,
                () -> service.execute(json("SELECT id FROM sales_order", null), context, "t2s-test-14", "req-14"));

        assertEquals(SqlQueryReason.SQL_TIMEOUT, error.reason());
        verify(jdbcTemplate, never()).query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Void>>any());
    }
}

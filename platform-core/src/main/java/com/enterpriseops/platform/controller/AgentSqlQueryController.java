package com.enterpriseops.platform.controller;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.RequestIdFilter;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.common.SqlQueryException;
import com.enterpriseops.platform.common.SqlQueryReason;
import com.enterpriseops.platform.dto.SqlQueryResponse;
import com.enterpriseops.platform.security.Permissions;
import com.enterpriseops.platform.security.RoleAccessGuard;
import com.enterpriseops.platform.security.TenantContext;
import com.enterpriseops.platform.security.TenantContextResolver;
import com.enterpriseops.platform.service.GatewayException;
import com.enterpriseops.platform.service.SqlQueryService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * M6：项目二 Text2SQL 的受限只读 SQL 接口（唯一新增入口）。
 *
 * <p>身份只来自服务端会话（Sa-Token）；V1 只允许 OPS_ADMIN（sql:query:read 权限点）。
 * 请求体/查询参数里的 tenantId / role / userId / datasetVersion 等字段不被读取、不参与任何判定。</p>
 */
@RestController
@RequestMapping("/api/v1/agent")
public class AgentSqlQueryController {

    private final TenantContextResolver tenantContextResolver;
    private final RoleAccessGuard roleAccessGuard;
    private final SqlQueryService sqlQueryService;

    public AgentSqlQueryController(TenantContextResolver tenantContextResolver,
                                   RoleAccessGuard roleAccessGuard,
                                   SqlQueryService sqlQueryService) {
        this.tenantContextResolver = tenantContextResolver;
        this.roleAccessGuard = roleAccessGuard;
        this.sqlQueryService = sqlQueryService;
    }

    @PostMapping("/sql-query")
    public Result<SqlQueryResponse> sqlQuery(@RequestBody(required = false) String rawBody) {
        Instant startedAt = Instant.now();
        String requestId = RequestIdFilter.currentRequestId();
        if (requestId == null || requestId.isBlank()) {
            requestId = "req-" + UUID.randomUUID();
        }
        String queryId = "t2s-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        TenantContext context;
        try {
            context = tenantContextResolver.resolve();
        } catch (GatewayException exception) {
            if (exception.errorCode() == ErrorCode.AUTHENTICATION_FAILED) {
                SqlQueryReason reason = SqlQueryReason.SQL_UNAUTHENTICATED;
                sqlQueryService.auditAccessFailure(queryId, requestId, null, rawBody, reason,
                        "authentication is required", startedAt);
                throw new SqlQueryException(reason, "authentication is required");
            }
            if (exception.errorCode() == ErrorCode.ACCESS_DENIED) {
                SqlQueryReason reason = SqlQueryReason.SQL_FORBIDDEN_ROLE;
                sqlQueryService.auditAccessFailure(queryId, requestId, null, rawBody, reason,
                        "sql-query is restricted to platform operations in V1", startedAt);
                throw new SqlQueryException(reason, "sql-query is restricted to platform operations (OPS_ADMIN) in V1");
            }
            throw exception;
        }

        try {
            roleAccessGuard.require(Permissions.SQL_QUERY_READ);
        } catch (GatewayException exception) {
            if (exception.errorCode() == ErrorCode.ACCESS_DENIED) {
                SqlQueryReason reason = SqlQueryReason.SQL_FORBIDDEN_ROLE;
                String detail = "sql-query is restricted to platform operations (OPS_ADMIN) in V1";
                sqlQueryService.auditAccessFailure(queryId, requestId, context, rawBody, reason, detail, startedAt);
                throw new SqlQueryException(reason, detail);
            }
            if (exception.errorCode() == ErrorCode.AUTHENTICATION_FAILED) {
                sqlQueryService.auditAccessFailure(queryId, requestId, null, rawBody,
                        SqlQueryReason.SQL_UNAUTHENTICATED, "authentication is required", startedAt);
                throw new SqlQueryException(SqlQueryReason.SQL_UNAUTHENTICATED, "authentication is required");
            }
            throw exception;
        }

        SqlQueryResponse response = sqlQueryService.execute(rawBody, context, queryId, requestId);
        return Result.success(requestId, response, null, null, startedAt);
    }
}

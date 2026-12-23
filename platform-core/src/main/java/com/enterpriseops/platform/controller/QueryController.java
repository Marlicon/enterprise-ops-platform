package com.enterpriseops.platform.controller;

import jakarta.validation.Valid;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.common.RequestIdFilter;
import com.enterpriseops.platform.security.TenantContextResolver;
import com.enterpriseops.platform.service.QueryExecutionGateway;
import com.enterpriseops.platform.service.QueryService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/queries")
public class QueryController {

    private final QueryExecutionGateway executionGateway;
    private final TenantContextResolver tenantContextResolver;

    public QueryController(QueryExecutionGateway executionGateway,
                           TenantContextResolver tenantContextResolver) {
        this.executionGateway = executionGateway;
        this.tenantContextResolver = tenantContextResolver;
    }

    @PostMapping
    public Result<QueryService.QueryResult> execute(@Valid @RequestBody QueryRequest request) {
        Instant startedAt = Instant.now();
        String requestId = RequestIdFilter.currentRequestId();
        QueryRequest normalizedRequest = request.withRequestId(
                requestId == null || requestId.isBlank()
                        ? RequestIdFilter.sanitize(request.requestId()) : requestId);
        if (normalizedRequest.requestId() == null || normalizedRequest.requestId().isBlank()) {
            throw new com.enterpriseops.platform.service.GatewayException(
                    com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "request id is required in X-Request-Id or request body");
        }
        QueryService.QueryResult result = executionGateway.submit(
                normalizedRequest, tenantContextResolver.resolve());
        return Result.success(normalizedRequest.requestId(), result,
                result.snapshotId(), result.metricVersion(), startedAt);
    }

    /** 取消本实例仍在排队/执行的查询；已经完成或未找到返回 false。 */
    @PostMapping("/{requestId}/cancel")
    public Result<Boolean> cancel(@PathVariable String requestId) {
        return Result.success(requestId, executionGateway.cancel(requestId),
                null, null, Instant.now());
    }
}

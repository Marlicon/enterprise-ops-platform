package com.enterpriseops.platform.common;

import org.springframework.http.HttpStatus;

/**
 * Text2SQL 受限只读 SQL 接口（/api/v1/agent/sql-query）的机器可读 reason 清单。
 *
 * <p>契约来源：项目二《Text2SQL 只读查询接口边界》§3.4。与其它接口不同，sql-query 的
 * {@code Result.reason} 返回下列机器码（SQL_*），{@code Result.message} 返回可展示的
 * 校验细节；{@code code} 仍沿用项目一既有数值错误码（便于日志/告警聚合），HTTP 状态按本表。</p>
 */
public enum SqlQueryReason {

    SQL_UNAUTHENTICATED(ErrorCode.AUTHENTICATION_FAILED, HttpStatus.UNAUTHORIZED, false),
    SQL_FORBIDDEN_ROLE(ErrorCode.ACCESS_DENIED, HttpStatus.FORBIDDEN, false),

    SQL_EMPTY(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_TOO_LONG(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_PARSE_ERROR(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_NOT_SINGLE_SELECT(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_FEATURE_NOT_ALLOWED(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_TABLE_NOT_ALLOWED(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_COLUMN_NOT_ALLOWED(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_FUNCTION_NOT_ALLOWED(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_SELECT_STAR_NOT_ALLOWED(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_LIMIT_INVALID(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),
    SQL_DUPLICATE_COLUMN(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, false),

    SQL_TIMEOUT(ErrorCode.QUERY_TIMEOUT, HttpStatus.GATEWAY_TIMEOUT, true),
    SQL_COST_REJECTED(ErrorCode.COST_GATE_REJECTED, HttpStatus.UNPROCESSABLE_ENTITY, true),
    SQL_RATE_LIMITED(ErrorCode.RATE_LIMITED, HttpStatus.TOO_MANY_REQUESTS, true),
    SQL_EXECUTION_ERROR(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR, false),
    SQL_UNAVAILABLE(ErrorCode.INTERNAL_ERROR, HttpStatus.SERVICE_UNAVAILABLE, true);

    private final ErrorCode errorCode;
    private final HttpStatus httpStatus;
    private final boolean retryable;

    SqlQueryReason(ErrorCode errorCode, HttpStatus httpStatus, boolean retryable) {
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return retryable;
    }
}

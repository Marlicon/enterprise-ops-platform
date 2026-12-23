package com.enterpriseops.platform.common;

/**
 * sql-query 专用异常：携带机器可读 {@link SqlQueryReason#name()} 与可展示的校验细节。
 *
 * <p>由 {@link GlobalExceptionHandler} 单独处理：{@code Result.reason} = reason 机器码，
 * {@code Result.message} = 可展示细节，{@code code} 沿用既有数值错误码。</p>
 */
public class SqlQueryException extends RuntimeException {

    private final SqlQueryReason reason;
    private final String detail;

    public SqlQueryException(SqlQueryReason reason, String detail) {
        super(detail == null ? reason.name() : detail);
        this.reason = reason;
        this.detail = detail == null ? reason.name() : detail;
    }

    public SqlQueryReason reason() {
        return reason;
    }

    public String detail() {
        return detail;
    }
}

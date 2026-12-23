package com.enterpriseops.platform.common;

public enum ErrorCode {
    SUCCESS(0, "success", false),
    VALIDATION_FAILED(10001, "request validation failed", false),
    AUTHENTICATION_FAILED(10002, "authentication failed", false),
    ACCESS_DENIED(10003, "access denied", false),
    SQL_POLICY_BLOCKED(10004, "SQL policy blocked", false),
    METRIC_DRIFT(10005, "metric drift detected", false),
    COST_GATE_REJECTED(10006, "cost gate rejected", false),
    ROW_POLICY_UNSUPPORTED(10009, "row-level policy unsupported for this statement shape", false),
    QUERY_TIMEOUT(10008, "query execution timed out", true),
    METRIC_NOT_FOUND(10007, "metric not found or disabled", false),
    RATE_LIMITED(10014, "rate limit exceeded", true),
    IDEMPOTENCY_CONFLICT(10015, "request id was already used with different parameters", false),
    QUOTA_EXCEEDED(10016, "query quota exceeded", true),
    // 同一 Idempotency-Key 正在被并发请求抢占（同参数）：可重试，重试后将返回已建工单。
    IDEMPOTENCY_IN_PROGRESS(10017, "the same Idempotency-Key is being processed; retry later", true),
    TICKET_NOT_CLOSED(10011, "工单未关闭，仅已关闭工单可评价", false),
    TICKET_ALREADY_RATED(10012, "该工单已提交满意度评价", false),
    SATISFACTION_SCORE_INVALID(10013, "评分需在 1 到 5 之间", false),
    BUSINESS_RESOURCE_NOT_FOUND(20001, "business resource not found", false),
    INTERNAL_ERROR(15000, "internal server error", true);

    private final int code;
    private final String message;
    private final boolean retryable;

    ErrorCode(int code, String message, boolean retryable) {
        this.code = code;
        this.message = message;
        this.retryable = retryable;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }

    public boolean retryable() {
        return retryable;
    }
}

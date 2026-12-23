package com.enterpriseops.platform.common;

import java.time.Duration;
import java.time.Instant;

/**
 * 统一响应包装。
 *
 * <p>{@code code} 保持数值向后兼容；HTTP 状态由 {@link GlobalExceptionHandler} 按错误语义设置。
 * 失败时 {@code reason} 携带机器可读的拒绝原因，{@code retryable} 告诉调用方是否值得重试，
 * {@code traceId} 与服务端日志串联。</p>
 */
public record Result<T>(
        int code,
        String message,
        String requestId,
        String snapshotId,
        T data,
        long costMs,
        Integer metricVersion,
        String traceId,
        Boolean retryable,
        String reason
) {
    public static <T> Result<T> success(String requestId, T data, String snapshotId, Integer metricVersion,
                                        Instant startedAt) {
        return new Result<>(ErrorCode.SUCCESS.code(), ErrorCode.SUCCESS.message(), requestId, snapshotId, data,
                Duration.between(startedAt, Instant.now()).toMillis(), metricVersion, null, false, null);
    }

    /** 兼容旧调用：不带语义细节的失败响应。 */
    public static <T> Result<T> failure(ErrorCode errorCode, String requestId) {
        return failure(errorCode, requestId, null, errorCode.retryable(), errorCode.message());
    }

    public static <T> Result<T> failure(ErrorCode errorCode, String requestId,
                                        String traceId, Boolean retryable, String reason) {
        return new Result<>(errorCode.code(), errorCode.message(), requestId, null, null, 0, null,
                traceId, retryable, reason);
    }
}

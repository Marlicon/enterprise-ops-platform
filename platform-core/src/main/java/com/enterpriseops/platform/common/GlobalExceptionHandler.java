package com.enterpriseops.platform.common;

import jakarta.validation.ConstraintViolationException;
import cn.dev33.satoken.exception.NotLoginException;
import com.enterpriseops.platform.service.GatewayException;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String RATE_LIMIT_RETRY_AFTER_SECONDS = "60";

    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<Result<Void>> handleGatewayException(GatewayException exception) {
        ErrorCode code = exception.errorCode();
        HttpStatus status = httpStatus(code);
        String traceId = traceId();
        String reason = exception.getMessage() == null ? code.message() : exception.getMessage();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (code == ErrorCode.RATE_LIMITED) {
            builder.header(HttpHeaders.RETRY_AFTER, RATE_LIMIT_RETRY_AFTER_SECONDS);
        }
        return builder.body(Result.failure(code, currentRequestId(), traceId, code.retryable(), reason));
    }

    /**
     * sql-query 专用：reason 返回机器可读 SQL_* 码、message 返回可展示细节（契约 §3.4），
     * code 仍沿用项目一既有数值错误码，HTTP 状态按 {@link SqlQueryReason#httpStatus()}。
     */
    @ExceptionHandler(SqlQueryException.class)
    public ResponseEntity<Result<Void>> handleSqlQueryException(SqlQueryException exception) {
        SqlQueryReason reason = exception.reason();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(reason.httpStatus());
        if (reason == SqlQueryReason.SQL_RATE_LIMITED) {
            builder.header(HttpHeaders.RETRY_AFTER, RATE_LIMIT_RETRY_AFTER_SECONDS);
        }
        Result<Void> body = new Result<>(reason.errorCode().code(), exception.detail(),
                currentRequestId(), null, null, 0, null, traceId(),
                reason.retryable(), reason.name());
        return builder.body(body);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class})
    public ResponseEntity<Result<Void>> handleValidationException(Exception exception) {
        String reason = exception.getMessage() == null
                ? ErrorCode.VALIDATION_FAILED.message() : exception.getMessage();
        return ResponseEntity.badRequest()
                .body(Result.failure(ErrorCode.VALIDATION_FAILED, currentRequestId(),
                        traceId(), false, reason));
    }

    @ExceptionHandler(NotLoginException.class)
    public ResponseEntity<Result<Void>> handleNotLoginException(NotLoginException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Result.failure(ErrorCode.AUTHENTICATION_FAILED, currentRequestId(),
                        traceId(), false, "authentication is required"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpectedException(Exception exception) {
        log.error("unexpected request failure, traceId={}", traceId(), exception);
        return ResponseEntity.internalServerError()
                .body(Result.failure(ErrorCode.INTERNAL_ERROR, currentRequestId(),
                        traceId(), true, "internal server error"));
    }

    /** 不存在的静态资源/路径返回 404，而不是被兜底成 500（如浏览器请求缺失的 favicon）。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResourceFound(NoResourceFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Result.failure(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND, currentRequestId(),
                        traceId(), false, "resource not found"));
    }

    /** 错误码 → HTTP 状态：数值 code 保持不变，仅状态语义化。 */
    private HttpStatus httpStatus(ErrorCode code) {
        return switch (code) {
            case AUTHENTICATION_FAILED -> HttpStatus.UNAUTHORIZED;
            case ACCESS_DENIED, ROW_POLICY_UNSUPPORTED, SQL_POLICY_BLOCKED, METRIC_DRIFT -> HttpStatus.FORBIDDEN;
            case VALIDATION_FAILED, IDEMPOTENCY_CONFLICT -> HttpStatus.BAD_REQUEST;
            case IDEMPOTENCY_IN_PROGRESS -> HttpStatus.CONFLICT;
            case METRIC_NOT_FOUND, BUSINESS_RESOURCE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RATE_LIMITED, QUOTA_EXCEEDED -> HttpStatus.TOO_MANY_REQUESTS;
            case COST_GATE_REJECTED -> HttpStatus.UNPROCESSABLE_ENTITY;
            case QUERY_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private String traceId() {
        String fromMdc = MDC.get("traceId");
        return fromMdc == null || fromMdc.isBlank() ? UUID.randomUUID().toString() : fromMdc;
    }

    private String currentRequestId() {
        String fromMdc = RequestIdFilter.currentRequestId();
        return fromMdc == null || fromMdc.isBlank() ? UUID.randomUUID().toString() : fromMdc;
    }
}

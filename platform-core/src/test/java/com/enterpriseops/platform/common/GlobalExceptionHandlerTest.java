package com.enterpriseops.platform.common;

import com.enterpriseops.platform.service.GatewayException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void mapsBusinessErrorsToSemanticStatuses() {
        assertStatus(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST);
        assertStatus(ErrorCode.ACCESS_DENIED, HttpStatus.FORBIDDEN);
        assertStatus(ErrorCode.SQL_POLICY_BLOCKED, HttpStatus.FORBIDDEN);
        assertStatus(ErrorCode.RATE_LIMITED, HttpStatus.TOO_MANY_REQUESTS);
        assertStatus(ErrorCode.QUERY_TIMEOUT, HttpStatus.GATEWAY_TIMEOUT);
        assertStatus(ErrorCode.COST_GATE_REJECTED, HttpStatus.UNPROCESSABLE_ENTITY);
        assertStatus(ErrorCode.METRIC_NOT_FOUND, HttpStatus.NOT_FOUND);
        assertStatus(ErrorCode.IDEMPOTENCY_CONFLICT, HttpStatus.BAD_REQUEST);
        assertStatus(ErrorCode.IDEMPOTENCY_IN_PROGRESS, HttpStatus.CONFLICT);
        assertStatus(ErrorCode.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private void assertStatus(ErrorCode code, HttpStatus expected) {
        ResponseEntity<Result<Void>> response =
                handler.handleGatewayException(new GatewayException(code, "reason-" + code.name()));
        assertEquals(expected, response.getStatusCode(), code.name());
        assertEquals(code.code(), response.getBody().code());
        assertEquals("reason-" + code.name(), response.getBody().reason());
        assertEquals(code.retryable(), response.getBody().retryable());
    }

    @Test
    void rateLimitedResponseCarriesRetryAfterHeader() {
        ResponseEntity<Result<Void>> response = handler.handleGatewayException(
                new GatewayException(ErrorCode.RATE_LIMITED, "too many"));

        assertEquals("60", response.getHeaders().getFirst("Retry-After"));
        assertTrue(response.getBody().retryable());
    }

    @Test
    void validationFailureIsNotRetryableAndKeepsNumericCode() {
        ResponseEntity<Result<Void>> response = handler.handleValidationException(
                new IllegalArgumentException("bad param"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(ErrorCode.VALIDATION_FAILED.code(), response.getBody().code());
        assertFalse(response.getBody().retryable());
        assertTrue(response.getBody().reason().contains("bad param"));
    }

    @Test
    void traceIdIsPresentOnFailures() {
        ResponseEntity<Result<Void>> response = handler.handleGatewayException(
                new GatewayException(ErrorCode.ACCESS_DENIED, "denied"));

        assertTrue(response.getBody().traceId() != null && !response.getBody().traceId().isBlank());
    }

    @Test
    void sqlQueryErrorsUseMachineReadableReasonAndReadableMessage() {
        ResponseEntity<Result<Void>> blocked = handler.handleSqlQueryException(
                new SqlQueryException(SqlQueryReason.SQL_TABLE_NOT_ALLOWED, "table is not in the allowlist: x"));

        assertEquals(HttpStatus.BAD_REQUEST, blocked.getStatusCode());
        assertEquals(ErrorCode.VALIDATION_FAILED.code(), blocked.getBody().code());
        assertEquals("SQL_TABLE_NOT_ALLOWED", blocked.getBody().reason());
        assertEquals("table is not in the allowlist: x", blocked.getBody().message());
        assertFalse(blocked.getBody().retryable());
        assertTrue(blocked.getBody().traceId() != null && !blocked.getBody().traceId().isBlank());

        ResponseEntity<Result<Void>> limited = handler.handleSqlQueryException(
                new SqlQueryException(SqlQueryReason.SQL_RATE_LIMITED, "query rate limit exceeded"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, limited.getStatusCode());
        assertEquals("SQL_RATE_LIMITED", limited.getBody().reason());
        assertTrue(limited.getBody().retryable());
        assertEquals("60", limited.getHeaders().getFirst("Retry-After"));

        ResponseEntity<Result<Void>> forbidden = handler.handleSqlQueryException(
                new SqlQueryException(SqlQueryReason.SQL_FORBIDDEN_ROLE, "only OPS_ADMIN"));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

        ResponseEntity<Result<Void>> timeout = handler.handleSqlQueryException(
                new SqlQueryException(SqlQueryReason.SQL_TIMEOUT, "query execution timed out"));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, timeout.getStatusCode());
        assertEquals("SQL_TIMEOUT", timeout.getBody().reason());
    }
}

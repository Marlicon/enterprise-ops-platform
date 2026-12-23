package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.SqlQueryAuditEvent;
import com.enterpriseops.platform.common.SqlQueryException;
import com.enterpriseops.platform.common.SqlQueryReason;
import com.enterpriseops.platform.dto.SqlQueryResponse;
import com.enterpriseops.platform.security.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;

import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * M6：项目二 Text2SQL 的受限只读 SQL 执行服务（POST /api/v1/agent/sql-query）。
 *
 * <p>链路：请求体解析 → 共享查询限流（与 /api/v1/queries 同一 actor 配额）→ 白名单子集校验 →
 * 成本闸门（EXPLAIN，复用现有阈值）→ 只读 JdbcTemplate 执行（超时 5s）→ 多取一行判断 truncated →
 * 写 sql_query_audit（成功/失败都落库）。执行只使用业务只读连接池；不接受客户端传入角色/租户/库。</p>
 */
@Service
public class SqlQueryService {

    private static final Logger log = LoggerFactory.getLogger(SqlQueryService.class);
    private static final DateTimeFormatter DATETIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_ERROR_MESSAGE_LENGTH = 512;

    private final SqlQueryValidator validator;
    private final QueryCostGate costGate;
    private final QueryRateLimiter rateLimiter;
    private final JdbcTemplate jdbcTemplate;
    private final SqlQueryAuditService auditService;
    private final SqlQueryWhitelist whitelist;
    private final ObjectMapper objectMapper;

    @Autowired
    public SqlQueryService(SqlQueryValidator validator,
                           QueryCostGate costGate,
                           QueryRateLimiter rateLimiter,
                           @Qualifier("jdbcTemplate") JdbcTemplate jdbcTemplate,
                           SqlQueryAuditService auditService,
                           SqlQueryWhitelist whitelist,
                           ObjectMapper objectMapper) {
        this.validator = validator;
        this.costGate = costGate;
        this.rateLimiter = rateLimiter;
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.whitelist = whitelist;
        this.objectMapper = objectMapper;
    }

    public SqlQueryResponse execute(String rawBody, TenantContext context, String queryId, String requestId) {
        Instant startedAt = Instant.now();
        String rawSql = null;
        SqlQueryValidator.ValidatedSql validated = null;
        try {
            JsonNode root;
            try {
                root = rawBody == null || rawBody.isBlank() ? null : objectMapper.readTree(rawBody);
            } catch (Exception exception) {
                throw new SqlQueryException(SqlQueryReason.SQL_EMPTY,
                        "request body must be a JSON object containing 'sql'");
            }
            if (root == null || !root.isObject()) {
                throw new SqlQueryException(SqlQueryReason.SQL_EMPTY,
                        "request body must be a JSON object containing 'sql'");
            }
            JsonNode sqlNode = root.get("sql");
            if (sqlNode == null || sqlNode.isNull() || !sqlNode.isTextual()) {
                throw new SqlQueryException(SqlQueryReason.SQL_EMPTY, "sql is required and must be a string");
            }
            rawSql = sqlNode.asText();
            int requestedLimit = parseRequestedLimit(root.get("limit"));

            // 与 /api/v1/queries 共用同一 actor 限流 key（同一 OPS 用户查询 + Text2SQL 合计配额）。
            String scopeKey = scopeKey(context);
            try {
                rateLimiter.check(scopeKey);
            } catch (GatewayException exception) {
                if (exception.errorCode() == com.enterpriseops.platform.common.ErrorCode.RATE_LIMITED) {
                    throw new SqlQueryException(SqlQueryReason.SQL_RATE_LIMITED,
                            "query rate limit exceeded; retry later");
                }
                throw exception;
            }

            validated = validator.validate(rawSql, requestedLimit);
            final String executionSql = validated.executionSql();

            // 复用现有 EXPLAIN 成本闸门（rows / query_cost 双阈值 + 缓存）。成本拒绝不执行 SQL。
            try {
                costGate.check(executionSql, new MapSqlParameterSource());
            } catch (GatewayException exception) {
                if (exception.errorCode() == com.enterpriseops.platform.common.ErrorCode.COST_GATE_REJECTED) {
                    throw new SqlQueryException(SqlQueryReason.SQL_COST_REJECTED,
                            exception.getMessage() == null ? "query rejected by cost gate; narrow the query"
                                    : exception.getMessage());
                }
                throw exception;
            }

            final List<String> types = new ArrayList<>();
            final List<List<Object>> collected = new ArrayList<>();
            jdbcTemplate.query(executionSql, (ResultSetExtractor<Void>) resultSet -> {
                ResultSetMetaData metadata = resultSet.getMetaData();
                int columnCount = metadata.getColumnCount();
                if (types.isEmpty()) {
                    for (int i = 1; i <= columnCount; i++) {
                        types.add(metadata.getColumnTypeName(i));
                    }
                }
                while (resultSet.next()) {
                    List<Object> row = new ArrayList<>(columnCount);
                    for (int i = 1; i <= columnCount; i++) {
                        row.add(normalizeValue(resultSet.getObject(i)));
                    }
                    collected.add(row);
                }
                return null;
            });

            boolean truncated = collected.size() > validated.resultLimit();
            List<List<Object>> rows = truncated
                    ? new ArrayList<>(collected.subList(0, validated.resultLimit()))
                    : collected;
            List<SqlQueryResponse.ColumnInfo> columns = new ArrayList<>();
            for (int i = 0; i < validated.outputColumns().size(); i++) {
                String type = i < types.size() ? types.get(i) : "UNKNOWN";
                columns.add(new SqlQueryResponse.ColumnInfo(validated.outputColumns().get(i), type));
            }
            long executionMs = Duration.between(startedAt, Instant.now()).toMillis();
            SqlQueryResponse response = new SqlQueryResponse(queryId, columns, rows, rows.size(), truncated,
                    executionMs, whitelist.datasetVersion(), whitelist.dataAsOf(), executionSql);
            audit(new SqlQueryAuditEvent(queryId, requestId, context.tenantId(), context.auditCaller(),
                    context.role(), context.actorId(), rawSql, executionSql,
                    String.join(",", validated.tables()), rows.size(), truncated, executionMs,
                    "PASS", null, null));
            return response;
        } catch (SqlQueryException exception) {
            recordFailure(queryId, requestId, context, rawSql, validated, exception.reason(),
                    exception.detail(), startedAt);
            throw exception;
        } catch (QueryTimeoutException exception) {
            log.warn("sql-query execution timed out, queryId={}", queryId);
            SqlQueryException mapped = new SqlQueryException(SqlQueryReason.SQL_TIMEOUT,
                    "query execution timed out; narrow the query or add filters");
            recordFailure(queryId, requestId, context, rawSql, validated, mapped.reason(), mapped.detail(), startedAt);
            throw mapped;
        } catch (GatewayException exception) {
            SqlQueryReason reason = switch (exception.errorCode()) {
                case RATE_LIMITED -> SqlQueryReason.SQL_RATE_LIMITED;
                case COST_GATE_REJECTED -> SqlQueryReason.SQL_COST_REJECTED;
                case QUERY_TIMEOUT -> SqlQueryReason.SQL_TIMEOUT;
                default -> SqlQueryReason.SQL_EXECUTION_ERROR;
            };
            SqlQueryException mapped = new SqlQueryException(reason,
                    reason == SqlQueryReason.SQL_EXECUTION_ERROR ? "query execution failed"
                            : (exception.getMessage() == null ? reason.name() : exception.getMessage()));
            recordFailure(queryId, requestId, context, rawSql, validated, reason, mapped.detail(), startedAt);
            throw mapped;
        } catch (DataAccessException exception) {
            boolean unavailable = exception instanceof CannotGetJdbcConnectionException
                    || exception instanceof DataAccessResourceFailureException;
            log.error("sql-query data access failure, queryId={}, unavailable={}", queryId, unavailable, exception);
            SqlQueryReason reason = unavailable ? SqlQueryReason.SQL_UNAVAILABLE : SqlQueryReason.SQL_EXECUTION_ERROR;
            String detail = unavailable ? "query service temporarily unavailable; retry later"
                    : "query execution failed";
            recordFailure(queryId, requestId, context, rawSql, validated, reason, detail, startedAt);
            throw new SqlQueryException(reason, detail);
        } catch (RuntimeException exception) {
            log.error("sql-query unexpected failure, queryId={}", queryId, exception);
            SqlQueryException mapped = new SqlQueryException(SqlQueryReason.SQL_EXECUTION_ERROR,
                    "query execution failed");
            recordFailure(queryId, requestId, context, rawSql, validated, mapped.reason(), mapped.detail(), startedAt);
            throw mapped;
        }
    }

    /** 未登录 / 角色不允许时的审计（controller 在会话解析/角色校验失败后调用）。 */
    public void auditAccessFailure(String queryId, String requestId, TenantContext context, String rawBody,
                                   SqlQueryReason reason, String detail, Instant startedAt) {
        String rawSql = null;
        if (rawBody != null && !rawBody.isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(rawBody);
                if (root != null && root.isObject() && root.path("sql").isTextual()) {
                    rawSql = root.get("sql").asText();
                }
            } catch (Exception ignored) {
                // access failure 审计尽力而为：body 非法时不记录 SQL
            }
        }
        String status = "DENIED";
        SqlQueryAuditEvent event = new SqlQueryAuditEvent(queryId, requestId,
                context == null ? null : context.tenantId(),
                context == null ? "anonymous" : context.auditCaller(),
                context == null ? null : context.role(),
                context == null ? null : context.actorId(),
                rawSql, null, null, null, null,
                Duration.between(startedAt, Instant.now()).toMillis(),
                status, reason.name(), truncate(detail));
        audit(event);
    }

    private void recordFailure(String queryId, String requestId, TenantContext context, String rawSql,
                               SqlQueryValidator.ValidatedSql validated, SqlQueryReason reason,
                               String detail, Instant startedAt) {
        String status = switch (reason) {
            case SQL_TIMEOUT -> "TIMEOUT";
            case SQL_EXECUTION_ERROR, SQL_UNAVAILABLE -> "FAILED";
            case SQL_UNAUTHENTICATED, SQL_FORBIDDEN_ROLE -> "DENIED";
            default -> "REJECTED";
        };
        SqlQueryAuditEvent event = new SqlQueryAuditEvent(queryId, requestId,
                context == null ? null : context.tenantId(),
                context == null ? "anonymous" : context.auditCaller(),
                context == null ? null : context.role(),
                context == null ? null : context.actorId(),
                rawSql,
                validated == null ? null : validated.executionSql(),
                validated == null ? null : String.join(",", validated.tables()),
                null, null,
                Duration.between(startedAt, Instant.now()).toMillis(),
                status, reason.name(), truncate(detail));
        audit(event);
    }

    private void audit(SqlQueryAuditEvent event) {
        auditService.record(event);
    }

    private int parseRequestedLimit(JsonNode node) {
        if (node == null || node.isNull()) {
            return SqlQueryValidator.DEFAULT_LIMIT;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new SqlQueryException(SqlQueryReason.SQL_LIMIT_INVALID,
                    "limit must be an integer between 1 and 200");
        }
        int value = node.intValue();
        if (value < 1 || value > SqlQueryValidator.MAX_LIMIT) {
            throw new SqlQueryException(SqlQueryReason.SQL_LIMIT_INVALID,
                    "limit must be an integer between 1 and 200");
        }
        return value;
    }

    /** 与 QueryService.snapshotScope 相同的限流 key 口径（OPS_ADMIN → actor:OPS_ADMIN:<id>）。 */
    private String scopeKey(TenantContext context) {
        if (context.tenantId() != null && !context.tenantId().isBlank()
                && !"platform".equals(context.tenantId())) {
            return "tenant:" + context.tenantId();
        }
        return "actor:" + context.role() + ":" + context.actorId();
    }

    private Object normalizeValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().format(DATETIME_FORMAT);
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime().toString();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.format(DATETIME_FORMAT);
        }
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        return value;
    }

    private String truncate(String detail) {
        if (detail == null) {
            return null;
        }
        return detail.length() <= MAX_ERROR_MESSAGE_LENGTH ? detail : detail.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }
}

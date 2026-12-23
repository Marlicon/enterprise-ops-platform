package com.enterpriseops.platform.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.entity.MetricDefinition;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class MetricCompiler {

    private final ObjectMapper objectMapper;

    public MetricCompiler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public CompiledMetric compile(MetricDefinition metric, List<String> groupBy,
                                  Map<String, String> filters, LocalDate start, LocalDate end, int limit) {
        List<Filter> equalFilters = filters.entrySet().stream()
                .map(entry -> new Filter(entry.getKey(), "EQ", entry.getValue()))
                .toList();
        return compileWithFilters(metric, groupBy, equalFilters, start, end, limit);
    }

    public CompiledMetric compile(MetricDefinition metric, List<String> groupBy,
                                  List<Filter> filters, LocalDate start, LocalDate end, int limit) {
        return compileWithFilters(metric, groupBy, filters, start, end, limit);
    }

    private CompiledMetric compileWithFilters(MetricDefinition metric, List<String> groupBy,
                                              List<Filter> filters, LocalDate start,
                                              LocalDate end, int limit) {
        // 维度和过滤字段必须先经过指标白名单校验，避免外部请求直接拼接任意 SQL 标识符。
        Set<String> allowedDimensions = parseSet(metric.getAllowedDimensions());
        Set<String> allowedFilters = parseSet(metric.getAllowedFilters());
        if (!allowedDimensions.containsAll(groupBy)
                || filters.stream().anyMatch(filter -> !allowedFilters.contains(filter.field()))) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "groupBy or filters contain values outside metric allowlists");
        }
        if (filters.stream().map(Filter::field).distinct().count() != filters.size()) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "a filter field can only be specified once");
        }
        // 这里只替换经过校验的结构；具体值使用命名参数，交给 JDBC/MyBatis 绑定，避免值注入。
        String sql = metric.getSqlTemplate()
                // 没有分组维度时使用常量 1，让聚合指标仍生成合法 SQL。
                .replace("{groupBy}", groupBy.isEmpty() ? "1" : String.join(", ", groupBy))
                .replace("{filters}", renderFilters(filters))
                .replace("{timeRange}", metric.getTimeDimension() + " BETWEEN :start AND :end")
                .replace("{limit}", Integer.toString(limit));
        return new CompiledMetric(sql, metric.getVersion());
    }

    private Set<String> parseSet(String json) {
        try {
            return Set.copyOf(objectMapper.readValue(json, new TypeReference<List<String>>() { }));
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR, "invalid metric allowlist", exception);
        }
    }

    private String renderFilters(List<Filter> filters) {
        // 过滤条件为空时使用恒真条件，让模板仍保持合法 SQL，同时不改变查询结果。
        return filters.isEmpty() ? "1 = 1" : filters.stream()
                .map(field -> field.field() + " " + toSqlOperator(field.op()) + " :" + field.field())
                .reduce((left, right) -> left + " AND " + right)
                .orElse("1 = 1");
    }

    private String toSqlOperator(String op) {
        return switch (op.toUpperCase()) {
            case "EQ", "=" -> "=";
            case "NE", "!=", "<>" -> "<>";
            case "GT" -> ">";
            case "GTE" -> ">=";
            case "LT" -> "<";
            case "LTE" -> "<=";
            case "LIKE" -> "LIKE";
            default -> throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "unsupported filter operator: " + op);
        };
    }

    public record Filter(String field, String op, String value) {
    }

    public record CompiledMetric(String sql, int version) {
    }
}

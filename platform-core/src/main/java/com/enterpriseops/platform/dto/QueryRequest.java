package com.enterpriseops.platform.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.List;

public record QueryRequest(
        String requestId,
        @NotBlank String metricId,
        List<String> groupBy,
        List<@Valid QueryFilter> filters,
        @Valid TimeRange timeRange,
        @Min(1) @Max(10000) int limit,
        String candidateSql
) {
    public QueryRequest {
        groupBy = groupBy == null ? List.of() : List.copyOf(groupBy);
        filters = filters == null ? List.of() : List.copyOf(filters);
    }

    public QueryRequest withRequestId(String resolvedRequestId) {
        return new QueryRequest(resolvedRequestId, metricId, groupBy, filters, timeRange, limit, candidateSql);
    }

    public record QueryFilter(
            @NotBlank String field,
            @NotBlank String op,
            @NotNull String value
    ) {
    }

    public record TimeRange(
            @NotNull LocalDate start,
            @NotNull LocalDate end
    ) {
    }
}

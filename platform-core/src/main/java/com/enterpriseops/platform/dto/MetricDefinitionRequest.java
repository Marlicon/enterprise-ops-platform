package com.enterpriseops.platform.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public record MetricDefinitionRequest(
        @NotBlank String domain,
        @NotBlank String metricName,
        @NotBlank String businessDefinition,
        @NotBlank String grain,
        @NotBlank String timeDimension,
        @NotBlank String sqlTemplate,
        @NotEmpty List<String> allowedDimensions,
        @NotEmpty List<String> allowedFilters,
        @NotBlank String owner
) {
}

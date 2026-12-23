package com.enterpriseops.platform.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 产品建档请求。billingCycle 仅允许 MONTHLY / YEARLY，status 固定 ON_SALE。
 */
public record CreateProductRequest(
        @NotBlank @Size(max = 64) String productCode,
        @NotBlank @Size(max = 200) String productName,
        @NotBlank @Size(max = 1000) String description,
        @NotBlank @Pattern(regexp = "MONTHLY|YEARLY") String billingCycle,
        @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal monthlyPrice,
        @NotBlank @Size(max = 64) String targetCustomerType
) {
    public CreateProductRequest {
        if (targetCustomerType == null || targetCustomerType.isBlank()) {
            targetCustomerType = "ENTERPRISE";
        }
    }
}

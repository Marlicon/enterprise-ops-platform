package com.enterpriseops.platform.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 创建销售订单请求。
 *
 * <p>managerId 不在此请求体中——只能从登录会话的 actorId 取，防止客户经理伪造他人名下订单。
 * campaignId 当前无建档接口，保持可空。</p>
 */
public record CreateOrderRequest(
        @NotNull Long enterpriseId,
        @NotNull Long productId,
        @NotNull @Min(1) Integer quantity,
        @NotNull @DecimalMin("0.01") BigDecimal totalAmount,
        Long campaignId
) {
}

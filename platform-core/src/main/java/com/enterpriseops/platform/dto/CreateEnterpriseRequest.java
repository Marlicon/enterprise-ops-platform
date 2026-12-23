package com.enterpriseops.platform.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 企业建档请求。统一社会信用代码由唯一键防重，重复提交由 Controller 转成 10001。
 */
public record CreateEnterpriseRequest(
        @NotBlank @Size(max = 200) String enterpriseName,
        @NotBlank @Size(max = 32) String creditCode,
        @NotBlank @Size(max = 100) String industry,
        @NotBlank @Size(max = 100) String region
) {
}

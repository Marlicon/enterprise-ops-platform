package com.enterpriseops.platform.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 创建服务工单请求。
 *
 * <p>enterpriseId 对平台角色必填（经 BusinessAccessGuard 校验），对企业管理员可空（后端强制覆盖为登录租户）。
 * slaDeadline 不接受前端传入，由后端按 priority 计算；status 固定 OPEN，assigneeId 为空。</p>
 */
public record CreateTicketRequest(
        Long enterpriseId,
        Long contractId,
        @NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 2000) String description,
        @NotBlank @Pattern(regexp = "CLOUD|IOT|NETWORK|ACCOUNT") String category,
        @NotBlank @Pattern(regexp = "LOW|NORMAL|HIGH|URGENT") String priority
) {
}

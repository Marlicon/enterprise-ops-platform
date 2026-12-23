package com.enterpriseops.platform.service;

import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.SaLoginModel;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.LoginRequest;
import com.enterpriseops.platform.dto.LoginResponse;
import com.enterpriseops.platform.entity.UserAccount;
import com.enterpriseops.platform.mapper.UserAccountMapper;
import com.enterpriseops.platform.security.Roles;
import org.springframework.stereotype.Service;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Locale;

@Service
public class AuthService {

    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();
    private final UserAccountMapper mapper;
    private final boolean allowLegacyNoop;

    public AuthService(UserAccountMapper mapper) {
        this(mapper, true); // 兼容既有单测与本地演示 profile。
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AuthService(UserAccountMapper mapper,
                       @org.springframework.beans.factory.annotation.Value("${SECURITY_ALLOW_NOOP:true}")
                       boolean allowLegacyNoop) {
        this.mapper = mapper;
        this.allowLegacyNoop = allowLegacyNoop;
    }

    public LoginResponse login(LoginRequest request) {
        UserAccount user = mapper.findByUsername(request.username());
        if (user == null || !"ACTIVE".equals(user.getStatus()) || !matches(request.password(), user.getPasswordHash())) {
            throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED, "invalid username or password");
        }
        // 统一角色格式，避免数据库大小写差异绕过动作权限判断。
        List<String> roles = mapper.findRoles(user.getId()).stream()
                .map(roleName -> roleName.toUpperCase(Locale.ROOT))
                .filter(Roles.KNOWN::contains)
                .distinct()
                .toList();
        // 未登记角色或空角色一律拒绝登录，不再走 ANALYST 隐式兜底（防止越权默认放行）。
        if (roles.isEmpty()) {
            throw new GatewayException(ErrorCode.ACCESS_DENIED,
                    "account has no registered role");
        }
        String role = roles.get(0);
        // Extra 便于令牌上下文传递；Token Session 作为服务端权威副本，避免依赖请求参数。
        StpUtil.login(user.getId(), new SaLoginModel()
                .setExtra("tenantId",
                        user.getEnterpriseId() == null ? "platform" : user.getEnterpriseId().toString())
                .setExtra("enterpriseId", user.getEnterpriseId())
                .setExtra("role", role));
        String callerType = Roles.isServiceRole(role) ? "service" : "human";
        StpUtil.getTokenSession()
                .set("tenantId", user.getEnterpriseId() == null ? "platform" : user.getEnterpriseId().toString())
                .set("role", role)
                .set("roles", roles)
                .set("callerType", callerType);
        if (user.getEnterpriseId() != null) {
            StpUtil.getTokenSession().set("enterpriseId", user.getEnterpriseId());
        }
        return new LoginResponse(StpUtil.getTokenValue(), user.getId(), user.getDisplayName(),
                user.getEnterpriseId(), roles);
    }

    private boolean matches(String rawPassword, String passwordHash) {
        if (passwordHash == null) {
            return false;
        }
        if (passwordHash.startsWith("{bcrypt}")) {
            return BCRYPT.matches(rawPassword, passwordHash.substring("{bcrypt}".length()));
        }
        // {noop} 仅保留给本地 seed 演示；生产 profile 显式拒绝明文口令。
        if (!allowLegacyNoop) {
            return false;
        }
        return passwordHash.equals("{noop}" + rawPassword);
    }
}

package com.enterpriseops.platform.security;

import cn.dev33.satoken.stp.StpUtil;
import org.springframework.stereotype.Component;

/** 当前登录用户 ID（Sa-Token loginId 即 user_account.id）。 */
@Component
public class CurrentUserProvider {
    public Long userId() {
        StpUtil.checkLogin();
        return Long.valueOf(StpUtil.getLoginIdAsString());
    }
}

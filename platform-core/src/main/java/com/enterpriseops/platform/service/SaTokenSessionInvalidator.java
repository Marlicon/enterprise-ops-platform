package com.enterpriseops.platform.service;

import cn.dev33.satoken.stp.StpUtil;
import org.springframework.stereotype.Component;

/** 生产实现：通过 Sa-Token 踢出用户全部登录会话。 */
@Component
public class SaTokenSessionInvalidator implements SessionInvalidator {
    @Override
    public void kickout(Object loginId) {
        StpUtil.kickout(loginId);
    }
}

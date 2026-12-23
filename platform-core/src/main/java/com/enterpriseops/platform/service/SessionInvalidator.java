package com.enterpriseops.platform.service;

/**
 * 会话失效通道：权限变更后强制让该用户的已登录会话重新登录，关闭提权窗口。
 * 单独抽成接口便于单测注入，不依赖 Sa-Token 的静态上下文。
 */
public interface SessionInvalidator {
    /** 踢出指定用户的所有会话。 */
    void kickout(Object loginId);
}

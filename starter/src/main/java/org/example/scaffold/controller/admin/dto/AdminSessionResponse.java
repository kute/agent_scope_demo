package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台登录态响应：用于页面判断是否需要登录、后台是否已启用。
 *
 * @param configured   是否已配置管理后台密码
 * @param authenticated 当前令牌是否有效
 */
public record AdminSessionResponse(boolean configured, boolean authenticated) {
}

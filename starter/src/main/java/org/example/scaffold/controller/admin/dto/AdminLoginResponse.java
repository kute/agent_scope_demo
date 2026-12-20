package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台登录响应。
 *
 * @param token            登录令牌，后续请求通过 {@code X-Admin-Token} 传递
 * @param expiresInSeconds 令牌有效期（秒）
 */
public record AdminLoginResponse(String token, long expiresInSeconds) {
}

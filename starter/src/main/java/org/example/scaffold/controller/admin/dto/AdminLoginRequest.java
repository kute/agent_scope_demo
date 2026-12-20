package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台登录请求。
 *
 * @param password 管理后台密码
 */
public record AdminLoginRequest(String password) {
}

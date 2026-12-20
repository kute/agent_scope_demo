package org.example.scaffold.controller.identity.dto;

import java.util.List;

/**
 * 当前用户响应体。
 *
 * @param userId        当前用户标识
 * @param roles         角色列表（按字典序）
 * @param authenticated 是否经过身份认证；鉴权关闭时为 {@code false}，此时 {@code userId} 取本地默认用户
 */
public record MeResponse(String userId, List<String> roles, boolean authenticated) {
}

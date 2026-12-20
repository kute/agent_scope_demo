package org.example.scaffold.controller.chat.dto;

/**
 * 切换会话权限档位的请求体。
 *
 * @param level 目标档位传输值：ask（默认询问）/ auto（无需询问）/ full（完全访问）
 */
public record UpdatePermissionLevelRequest(String level) {
}

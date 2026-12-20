package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台对话历史条目。
 *
 * @param messageId 消息标识
 * @param sessionId 会话标识
 * @param runId     所属 run
 * @param role      角色
 * @param content   解密后的正文（解密失败时为占位文案）
 * @param createdAt 创建时间（epoch 毫秒）
 */
public record AdminMessageItem(
        String messageId, String sessionId, String runId, String role, String content, long createdAt) {
}

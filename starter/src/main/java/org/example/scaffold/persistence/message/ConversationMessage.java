package org.example.scaffold.persistence.message;

import java.util.Locale;
import java.util.Set;

/**
 * 会话消息的内存模型：{@code content} 始终为明文，落库时由 {@code JdbcConversationMessageStore}
 * 通过 {@code SensitiveTextCipher} 加密为 {@code ENC1:} 密文，读取时再解密。
 *
 * <p>{@code toString()} 不输出正文，避免日志或异常信息意外泄露用户输入与模型输出。
 *
 * @param messageId   消息标识（主键）
 * @param sessionId   会话标识
 * @param runId       归属 run 标识，可为空（如系统预置消息）
 * @param userId      所属用户标识
 * @param role        消息角色：仅支持 {@code USER} / {@code ASSISTANT}
 * @param content     明文正文，不能为空串
 * @param contentType 内容类型，空时默认 {@code text}
 * @param metadataJson 低敏摘要 JSON（如 usage / model），不得包含密钥或正文
 * @param createdAt   创建时间（epoch millis）
 */
public record ConversationMessage(
        String messageId,
        String sessionId,
        String runId,
        String userId,
        String role,
        String content,
        String contentType,
        String metadataJson,
        long createdAt) {

    /** 允许的消息角色集合。 */
    private static final Set<String> ALLOWED_ROLES = Set.of("USER", "ASSISTANT");

    /** 规范化构造：校验必填字段、角色白名单与时间戳。 */
    public ConversationMessage {
        requireText(messageId, "messageId");
        requireText(sessionId, "sessionId");
        requireText(userId, "userId");
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("消息角色不能为空");
        }
        String normalizedRole = role.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_ROLES.contains(normalizedRole)) {
            throw new IllegalArgumentException("消息角色仅支持 USER / ASSISTANT: " + role);
        }
        role = normalizedRole;
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("消息正文不能为空");
        }
        contentType = contentType == null || contentType.isBlank() ? "text" : contentType.trim();
        if (metadataJson != null && metadataJson.isBlank()) {
            metadataJson = null;
        }
        if (createdAt <= 0) {
            throw new IllegalArgumentException("createdAt 必须为正数时间戳");
        }
    }

    /** 日志友好字符串：正文仅输出长度，不输出内容。 */
    @Override
    public String toString() {
        return "ConversationMessage[messageId=" + messageId
                + ", sessionId=" + sessionId
                + ", runId=" + runId
                + ", userId=" + userId
                + ", role=" + role
                + ", contentLength=" + content.length()
                + ", contentType=" + contentType
                + ", createdAt=" + createdAt + "]";
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }
}

package org.example.scaffold.controller.chat.dto;

import java.util.List;
import org.example.scaffold.attachment.AttachmentMetadataCodec;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.persistence.message.ConversationMessage;

/**
 * 历史消息条目响应：正文由存储层解密后返回，仅暴露必要低敏字段。
 *
 * @param messageId    消息标识
 * @param runId        归属 run 标识，可为空
 * @param role         消息角色（{@code USER} / {@code ASSISTANT}）
 * @param content      解密后的正文
 * @param contentType  内容类型
 * @param metadataJson 低敏摘要 JSON，可为空
 * @param attachments  消息携带的附件（由 metadataJson 解析），无附件时为空列表
 * @param createdAt    创建时间（epoch millis）
 */
public record MessageItemResponse(
        String messageId,
        String runId,
        String role,
        String content,
        String contentType,
        String metadataJson,
        List<AttachmentRef> attachments,
        long createdAt) {

    /**
     * 由存储消息构建响应。
     *
     * @param message 已解密的消息
     * @return 消息条目响应
     */
    public static MessageItemResponse from(ConversationMessage message) {
        return new MessageItemResponse(
                message.messageId(),
                message.runId(),
                message.role(),
                message.content(),
                message.contentType(),
                message.metadataJson(),
                AttachmentMetadataCodec.decode(message.metadataJson()),
                message.createdAt());
    }
}

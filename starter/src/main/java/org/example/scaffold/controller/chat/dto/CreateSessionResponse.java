package org.example.scaffold.controller.chat.dto;

import org.example.scaffold.chat.session.ChatSessionService;

/**
 * 新建会话响应体：{@code {sessionId, createdAt}}。
 *
 * <p>会话没有独立表，新建的会话标识在首次创建 run 时才落库，因此此时还不会出现在会话列表中。
 *
 * @param sessionId 会话标识
 * @param createdAt 创建时间（epoch millis）
 */
public record CreateSessionResponse(String sessionId, long createdAt) {

    /**
     * 由业务结果构建响应。
     *
     * @param created 新建会话结果
     * @return 新建会话响应
     */
    public static CreateSessionResponse from(ChatSessionService.CreatedSession created) {
        return new CreateSessionResponse(created.sessionId(), created.createdAt());
    }
}

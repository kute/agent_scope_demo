package org.example.scaffold.controller.chat.dto;

import org.example.scaffold.chat.session.ChatSessionService;

/**
 * 会话摘要响应体。
 *
 * @param sessionId    会话标识
 * @param title        会话标题（最早一条用户消息，单行截断），无用户消息时为空
 * @param lastActiveAt 最近活跃时间（epoch millis）
 * @param activeRunId  当前活跃 run 标识，无活跃 run 时为空；页面据此自动重连事件流
 * @param running      是否有活跃 run
 */
public record SessionSummaryResponse(
        String sessionId,
        String title,
        long lastActiveAt,
        String activeRunId,
        boolean running) {

    /**
     * 由业务摘要构建响应。
     *
     * @param summary 会话摘要
     * @return 会话摘要响应
     */
    public static SessionSummaryResponse from(ChatSessionService.ChatSessionSummary summary) {
        return new SessionSummaryResponse(
                summary.sessionId(),
                summary.title(),
                summary.lastActiveAt(),
                summary.activeRunId(),
                summary.running());
    }
}

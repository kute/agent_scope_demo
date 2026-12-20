package org.example.scaffold.persistence.session;

/**
 * 会话列表的持久化行对象：由 {@code agent_run} 聚合得到，标题为会话内最早一条用户消息的明文。
 *
 * <p>{@code toString()} 不输出标题正文，避免日志意外泄露用户输入。
 *
 * @param sessionId    会话标识
 * @param lastActiveAt 最近一次 run 创建时间（epoch millis）
 * @param activeRunId  当前活跃 run 标识（QUEUED / RUNNING），无活跃 run 时为空
 * @param title        会话标题（最早一条用户消息明文），无用户消息时为空
 */
public record ChatSessionRecord(
        String sessionId, long lastActiveAt, String activeRunId, String title) {

    /** 日志友好字符串：标题仅输出是否存在。 */
    @Override
    public String toString() {
        return "ChatSessionRecord[sessionId=" + sessionId
                + ", lastActiveAt=" + lastActiveAt
                + ", activeRunId=" + activeRunId
                + ", hasTitle=" + (title != null) + "]";
    }
}

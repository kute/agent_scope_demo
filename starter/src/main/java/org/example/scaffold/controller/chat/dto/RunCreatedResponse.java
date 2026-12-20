package org.example.scaffold.controller.chat.dto;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.example.scaffold.persistence.run.AgentRunRecord;

/**
 * 创建 run 响应体：{@code {runId, sessionId, status, streamUrl, createdAt}}。
 *
 * @param runId     运行标识
 * @param sessionId 会话标识
 * @param status    当前状态枚举名
 * @param streamUrl SSE 订阅路径
 * @param createdAt 创建时间（epoch millis）
 */
public record RunCreatedResponse(
        String runId,
        String sessionId,
        String status,
        String streamUrl,
        long createdAt) {

    /**
     * 由 run 记录构建响应。
     *
     * @param run run 记录
     * @return 创建响应
     */
    public static RunCreatedResponse from(AgentRunRecord run) {
        String encodedRunId = URLEncoder.encode(run.runId(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        return new RunCreatedResponse(
                run.runId(),
                run.sessionId(),
                run.status().name(),
                "/api/chat/runs/" + encodedRunId + "/stream",
                run.createdAt());
    }
}

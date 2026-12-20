package org.example.scaffold.controller.chat.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.scaffold.persistence.run.AgentRunRecord;

/**
 * run 状态查询响应体：状态、错误码与安全文案、用量及最终消息引用。
 *
 * <p>不返回用户输入正文、模型输出正文或任何内部密文；最终消息通过历史消息接口或输出消息标识获取。
 *
 * @param runId          运行标识
 * @param sessionId      会话标识
 * @param status         当前状态枚举名
 * @param inputMessageId 输入消息标识
 * @param outputMessageId 输出消息标识
 * @param errorCode      失败错误码
 * @param errorMessage   失败安全文案
 * @param usage          模型用量 JSON 对象，可为空
 * @param attempt        已尝试次数
 * @param maxAttempts    最大尝试次数
 * @param cancelRequested 是否已请求取消
 * @param traceId        链路追踪标识
 * @param createdAt      创建时间（epoch millis）
 * @param startedAt      首次开始时间（epoch millis），可为空
 * @param finishedAt     终态时间（epoch millis），可为空
 * @param updatedAt      最后更新时间（epoch millis）
 */
public record RunResponse(
        String runId,
        String sessionId,
        String status,
        String inputMessageId,
        String outputMessageId,
        String errorCode,
        String errorMessage,
        JsonNode usage,
        int attempt,
        int maxAttempts,
        boolean cancelRequested,
        String traceId,
        long createdAt,
        Long startedAt,
        Long finishedAt,
        long updatedAt) {

    /**
     * 由 run 记录构建响应。
     *
     * @param run          run 记录
     * @param objectMapper JSON 序列化器（解析用量摘要）
     * @return 查询响应
     */
    public static RunResponse from(AgentRunRecord run, ObjectMapper objectMapper) {
        return new RunResponse(
                run.runId(),
                run.sessionId(),
                run.status().name(),
                run.inputMessageId(),
                run.outputMessageId(),
                run.errorCode(),
                run.errorMessage(),
                parseUsage(run.usageJson(), objectMapper),
                run.attempt(),
                run.maxAttempts(),
                run.cancelRequested(),
                run.traceId(),
                run.createdAt(),
                run.startedAt(),
                run.finishedAt(),
                run.updatedAt());
    }

    /** 解析 usage JSON；为空或非法 JSON 时返回 {@code null}，不影响状态查询。 */
    private static JsonNode parseUsage(String usageJson, ObjectMapper objectMapper) {
        if (usageJson == null || usageJson.isBlank() || objectMapper == null) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(usageJson);
            return node == null || node.isNull() ? null : node;
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}

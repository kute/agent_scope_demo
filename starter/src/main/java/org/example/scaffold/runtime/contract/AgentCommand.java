package org.example.scaffold.runtime.contract;

import java.util.List;
import java.util.Objects;

/**
 * Agent 执行命令：一次 run 的最小输入。
 *
 * @param runId         运行标识，同时作为事件日志分区键与幂等键
 * @param sessionId     会话标识，同一会话的命令在 Kafka 中保持有序
 * @param userId        用户标识，用于归属校验与权限隔离
 * @param input         用户输入文本（仅发送附件时为占位文案；确认恢复时为确认动作说明文案）
 * @param traceId       链路追踪标识，可为空
 * @param attachments   本次输入携带的附件，无附件时为空列表
 * @param confirmations 本次携带的人工确认决定（HITL），无确认时为空列表
 * @param requestTools 本次请求级工具定义，无时为空列表
 * @param externalExecutions 本次携带的外部执行工具结果，无时为空列表
 */
public record AgentCommand(
        String runId,
        String sessionId,
        String userId,
        String input,
        String traceId,
        List<AgentAttachment> attachments,
        List<AgentConfirmation> confirmations,
        List<AgentRequestTool> requestTools,
        List<AgentExternalExecutionResult> externalExecutions) {

    /** 紧凑构造器：对必填字段做快速校验，避免空值流入运行时。 */
    public AgentCommand {
        Objects.requireNonNull(runId, "runId 不能为空");
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(userId, "userId 不能为空");
        Objects.requireNonNull(input, "input 不能为空");
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        confirmations = confirmations == null ? List.of() : List.copyOf(confirmations);
        requestTools = requestTools == null ? List.of() : List.copyOf(requestTools);
        externalExecutions = externalExecutions == null ? List.of() : List.copyOf(externalExecutions);
    }

    /**
     * 兼容构造器：无请求级工具、无外部执行结果。
     *
     * @param runId         运行标识
     * @param sessionId     会话标识
     * @param userId        用户标识
     * @param input         用户输入文本
     * @param traceId       链路追踪标识，可为空
     * @param attachments   本次输入携带的附件
     * @param confirmations 人工确认决定
     */
    public AgentCommand(
            String runId,
            String sessionId,
            String userId,
            String input,
            String traceId,
            List<AgentAttachment> attachments,
            List<AgentConfirmation> confirmations) {
        this(runId, sessionId, userId, input, traceId, attachments, confirmations, List.of(), List.of());
    }

    /**
     * 兼容构造器：无附件、无确认场景。
     *
     * @param runId     运行标识
     * @param sessionId 会话标识
     * @param userId    用户标识
     * @param input     用户输入文本
     * @param traceId   链路追踪标识，可为空
     */
    public AgentCommand(String runId, String sessionId, String userId, String input, String traceId) {
        this(runId, sessionId, userId, input, traceId, List.of(), List.of());
    }

    /**
     * 兼容构造器：无确认场景。
     *
     * @param runId       运行标识
     * @param sessionId   会话标识
     * @param userId      用户标识
     * @param input       用户输入文本
     * @param traceId     链路追踪标识，可为空
     * @param attachments 本次输入携带的附件
     */
    public AgentCommand(
            String runId,
            String sessionId,
            String userId,
            String input,
            String traceId,
            List<AgentAttachment> attachments) {
        this(runId, sessionId, userId, input, traceId, attachments, List.of());
    }
}

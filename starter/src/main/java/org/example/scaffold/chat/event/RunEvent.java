package org.example.scaffold.chat.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Objects;

/**
 * 事件日志与 SSE 共用的事件载荷（稳定 JSON 结构，不暴露 SDK 事件类）。
 *
 * <p>字段按事件类型按需填充，空字段不序列化。约定：
 * <ul>
 *   <li>{@code run_started}：{@code runId, sessionId, traceId}</li>
 *   <li>{@code thinking}/{@code content}：{@code runId, delta}</li>
 *   <li>{@code tool_start}：{@code runId, toolCallId, name}</li>
 *   <li>{@code tool_end}：{@code runId, toolCallId, name, state, durationMs}</li>
 *   <li>{@code prompt}：{@code runId, name（注入来源）, delta（注入文本）}</li>
 *   <li>{@code context}：{@code runId, callIndex, items, toolNames}</li>
 *   <li>{@code tool_args}/{@code tool_result}：{@code runId, toolCallId, name, delta}</li>
 *   <li>{@code usage}：{@code runId, usageJson}</li>
 *   <li>{@code confirm_required}：{@code runId, pendingToolCalls}</li>
 *   <li>{@code external_execution_required}：{@code runId, pendingToolCalls}</li>
 *   <li>{@code run_completed}：{@code runId, status, usage, outputMessageId}</li>
 *   <li>{@code run_failed}：{@code runId, code, message}</li>
 *   <li>{@code run_cancelled}：{@code runId, reason}</li>
 * </ul>
 *
 * <p>事件正文包含用户内容与模型输出，因此日志中禁止直接输出 {@code delta} 等字段。
 *
 * @param type           事件类型
 * @param runId          运行标识
 * @param sessionId      会话标识（run_started 使用）
 * @param traceId        链路追踪标识（run_started 使用）
 * @param delta          增量文本（thinking/content/prompt/tool_args/tool_result 使用）
 * @param toolCallId     工具调用标识
 * @param name           工具名称或提示词注入来源
 * @param state          工具状态
 * @param durationMs     工具耗时毫秒
 * @param status         终态状态
 * @param outputMessageId 输出消息标识
 * @param usageJson      用量 JSON
 * @param code           失败错误码
 * @param message        安全失败文案
 * @param reason         取消原因
 * @param callIndex      模型调用序号（context 使用）
 * @param items          上下文注入的消息摘要（context 使用）
 * @param toolNames      本次模型调用可用的工具名称（context 使用）
 * @param pendingToolCalls 等待人工确认的工具调用（confirm_required 使用）
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunEvent(
        RunEventType type,
        String runId,
        String sessionId,
        String traceId,
        String delta,
        String toolCallId,
        String name,
        String state,
        Long durationMs,
        String status,
        String outputMessageId,
        String usageJson,
        String code,
        String message,
        String reason,
        Integer callIndex,
        List<RunContextItem> items,
        List<String> toolNames,
        List<RunPendingToolCall> pendingToolCalls) {

    /** 规范化构造：校验事件类型与运行标识。 */
    public RunEvent {
        if (type == null) {
            throw new IllegalArgumentException("事件类型不能为空");
        }
        requireText(runId, "runId");
    }

    /** 是否为终态事件。 */
    public boolean isTerminal() {
        return type.isTerminal();
    }

    /** 运行开始事件。 */
    public static RunEvent started(String runId, String sessionId, String traceId) {
        return new RunEvent(RunEventType.RUN_STARTED, runId, sessionId, traceId,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** 思考增量事件。 */
    public static RunEvent thinking(String runId, String delta) {
        return new RunEvent(RunEventType.THINKING, runId, null, null,
                delta, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** 正文增量事件。 */
    public static RunEvent content(String runId, String delta) {
        return new RunEvent(RunEventType.CONTENT, runId, null, null,
                delta, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** 工具开始事件。 */
    public static RunEvent toolStart(String runId, String toolCallId, String name) {
        return new RunEvent(RunEventType.TOOL_START, runId, null, null,
                null, toolCallId, name, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** 工具结束事件。 */
    public static RunEvent toolEnd(
            String runId, String toolCallId, String name, String state, long durationMs) {
        return new RunEvent(RunEventType.TOOL_END, runId, null, null,
                null, toolCallId, name, state, durationMs, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 提示词注入事件：{@code name} 为注入来源，{@code delta} 为注入文本。 */
    public static RunEvent prompt(String runId, String source, String text) {
        return new RunEvent(RunEventType.PROMPT, runId, null, null,
                text, null, source, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** 上下文注入事件：一次模型调用前送入模型的消息摘要与工具清单。 */
    public static RunEvent context(
            String runId, int callIndex, List<RunContextItem> items, List<String> toolNames) {
        return new RunEvent(RunEventType.CONTEXT, runId, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                callIndex, items, toolNames, null);
    }

    /** 工具入参增量事件。 */
    public static RunEvent toolArgs(String runId, String toolCallId, String name, String delta) {
        return new RunEvent(RunEventType.TOOL_ARGS, runId, null, null,
                delta, toolCallId, name, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 工具结果增量事件。 */
    public static RunEvent toolResult(String runId, String toolCallId, String name, String delta) {
        return new RunEvent(RunEventType.TOOL_RESULT, runId, null, null,
                delta, toolCallId, name, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 单次模型调用 token 用量事件。 */
    public static RunEvent usage(String runId, String usageJson) {
        return new RunEvent(RunEventType.USAGE, runId, null, null,
                null, null, null, null, null, null, null, usageJson, null, null, null,
                null, null, null, null);
    }

    /** 待人工确认事件（HITL 暂停）：本次 run 正常结束，下一次调用必须携带确认决定。 */
    public static RunEvent confirmRequired(String runId, List<RunPendingToolCall> pendingToolCalls) {
        return new RunEvent(RunEventType.CONFIRM_REQUIRED, runId, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, pendingToolCalls);
    }

    /** 待外部执行事件（外部工具暂停）：本次 run 结束，下一次调用必须携带外部执行结果。 */
    public static RunEvent externalExecutionRequired(
            String runId, List<RunPendingToolCall> pendingToolCalls) {
        return new RunEvent(RunEventType.EXTERNAL_EXECUTION_REQUIRED, runId, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, pendingToolCalls);
    }

    /** 正常完成终态事件。 */
    public static RunEvent completed(
            String runId, String status, String usageJson, String outputMessageId) {
        return new RunEvent(RunEventType.RUN_COMPLETED, runId, null, null,
                null, null, null, null, null, status, outputMessageId, usageJson, null, null, null,
                null, null, null, null);
    }

    /** 失败终态事件。 */
    public static RunEvent failed(String runId, String code, String message) {
        return new RunEvent(RunEventType.RUN_FAILED, runId, null, null,
                null, null, null, null, null, null, null, null, code, message, null, null, null, null, null);
    }

    /** 取消终态事件。 */
    public static RunEvent cancelled(String runId, String reason) {
        return new RunEvent(RunEventType.RUN_CANCELLED, runId, null, null,
                null, null, null, null, null, null, null, null, null, null, reason, null, null, null, null);
    }

    /** 日志友好字符串：不输出增量正文与错误细节。 */
    @Override
    public String toString() {
        return "RunEvent[type=" + type
                + ", runId=" + runId
                + ", deltaLength=" + (delta == null ? 0 : delta.length())
                + ", code=" + code + "]";
    }

    private static void requireText(String value, String name) {
        if (Objects.isNull(value) || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }
}

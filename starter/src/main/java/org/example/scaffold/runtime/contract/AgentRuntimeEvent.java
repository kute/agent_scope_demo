package org.example.scaffold.runtime.contract;

import java.util.List;

/**
 * 稳定的运行时事件：屏蔽 AgentScope SDK 事件类，供 Worker、SSE 与审计层消费。
 *
 * <p>使用 sealed interface + record，保证事件集合可控、可穷举，避免把 SDK 内部事件直接泄漏到上层。
 * 所有事件都携带 {@code runId}，便于在异步链路中定位归属。
 */
public sealed interface AgentRuntimeEvent
        permits AgentRuntimeEvent.Start,
                AgentRuntimeEvent.Thinking,
                AgentRuntimeEvent.ThinkingEnd,
                AgentRuntimeEvent.Content,
                AgentRuntimeEvent.ToolStart,
                AgentRuntimeEvent.ToolEnd,
                AgentRuntimeEvent.Prompt,
                AgentRuntimeEvent.Context,
                AgentRuntimeEvent.ToolArgs,
                AgentRuntimeEvent.ToolResult,
                AgentRuntimeEvent.Usage,
                AgentRuntimeEvent.ConfirmRequired,
                AgentRuntimeEvent.ExternalExecutionRequired,
                AgentRuntimeEvent.End,
                AgentRuntimeEvent.Error {

    /**
     * 事件种类，对应 SSE 的 event 名称（小写下划线形式由上层转换）。
     */
    enum Kind {
        START,
        THINKING,
        THINKING_END,
        CONTENT,
        TOOL_START,
        TOOL_END,
        /** 提示词注入（系统提示词、运行时 hint）。 */
        PROMPT,
        /** 一次模型调用前注入的上下文消息与工具清单。 */
        CONTEXT,
        /** 工具入参增量。 */
        TOOL_ARGS,
        /** 工具结果增量。 */
        TOOL_RESULT,
        /** 单次模型调用的 token 用量。 */
        USAGE,
        /** 工具调用等待人工确认（HITL 暂停）。 */
        CONFIRM_REQUIRED,
        /** 工具调用等待外部执行（外部工具暂停）。 */
        EXTERNAL_EXECUTION_REQUIRED,
        END,
        ERROR
    }

    /** 运行标识。 */
    String runId();

    /** 事件种类。 */
    Kind kind();

    /**
     * Agent 开始执行。
     *
     * @param runId     运行标识
     * @param sessionId 会话标识
     * @param traceId   链路追踪标识，可为空
     */
    record Start(String runId, String sessionId, String traceId) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.START;
        }
    }

    /**
     * 思考增量。
     *
     * @param runId 运行标识
     * @param delta 本次增量文本
     */
    record Thinking(String runId, String delta) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.THINKING;
        }
    }

    /**
     * 思考阶段结束。
     *
     * @param runId 运行标识
     */
    record ThinkingEnd(String runId) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.THINKING_END;
        }
    }

    /**
     * 正文增量。
     *
     * @param runId 运行标识
     * @param delta 本次增量文本
     */
    record Content(String runId, String delta) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.CONTENT;
        }
    }

    /**
     * 工具调用开始。
     *
     * @param runId      运行标识
     * @param toolCallId 工具调用标识
     * @param name       工具名称
     */
    record ToolStart(String runId, String toolCallId, String name) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.TOOL_START;
        }
    }

    /**
     * 工具调用结束。
     *
     * @param runId      运行标识
     * @param toolCallId 工具调用标识
     * @param name       工具名称
     * @param state      结果状态（SUCCESS / ERROR 等，来自 SDK）
     * @param durationMs 调用耗时（毫秒），无法计算时为 0
     */
    record ToolEnd(String runId, String toolCallId, String name, String state, long durationMs)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.TOOL_END;
        }
    }

    /**
     * 提示词注入事件：系统提示词或运行时注入的 hint。
     *
     * @param runId  运行标识
     * @param source 注入来源，例如 {@code system_prompt} 或 SDK hint 的来源标识
     * @param text   注入文本
     */
    record Prompt(String runId, String source, String text) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.PROMPT;
        }
    }

    /**
     * 上下文注入事件：一次模型调用前实际送入模型的消息列表与工具清单。
     *
     * @param runId     运行标识
     * @param callIndex 本次 run 内第几次模型调用，从 1 开始
     * @param items     注入的消息摘要（系统提示词、历史消息、本轮输入）
     * @param toolNames 本次调用可用的工具名称
     */
    record Context(
            String runId, int callIndex, List<AgentContextItem> items, List<String> toolNames)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.CONTEXT;
        }
    }

    /**
     * 工具入参增量事件。
     *
     * @param runId      运行标识
     * @param toolCallId 工具调用标识
     * @param name       工具名称
     * @param delta      入参增量文本（通常是 JSON 片段）
     */
    record ToolArgs(String runId, String toolCallId, String name, String delta)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.TOOL_ARGS;
        }
    }

    /**
     * 工具结果增量事件。
     *
     * @param runId      运行标识
     * @param toolCallId 工具调用标识
     * @param name       工具名称
     * @param delta      结果增量文本
     */
    record ToolResult(String runId, String toolCallId, String name, String delta)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.TOOL_RESULT;
        }
    }

    /**
     * 单次模型调用的 token 用量事件。
     *
     * <p>字段直接对应 SDK {@code ChatUsage}，便于页面按「输入 / 输出 / 缓存 / 推理 / 工具提示」分部分展示；
     * 累计值由运行时补齐，便于底部状态栏直接展示总量。
     *
     * @param runId                   运行标识
     * @param callIndex               本次 run 内第几次模型调用，从 1 开始
     * @param inputTokens             输入 token
     * @param outputTokens            输出 token
     * @param cachedTokens            命中缓存的输入 token
     * @param cacheCreationTokens     写入缓存的 token
     * @param reasoningTokens         推理（思考）token
     * @param toolUsePromptTokens     工具提示 token
     * @param totalTokens             本次调用总 token
     * @param cumulativeInputTokens   本次 run 累计输入 token
     * @param cumulativeOutputTokens  本次 run 累计输出 token
     * @param cumulativeTotalTokens   本次 run 累计总 token
     */
    record Usage(
            String runId,
            int callIndex,
            int inputTokens,
            int outputTokens,
            int cachedTokens,
            int cacheCreationTokens,
            int reasoningTokens,
            int toolUsePromptTokens,
            int totalTokens,
            long cumulativeInputTokens,
            long cumulativeOutputTokens,
            long cumulativeTotalTokens)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.USAGE;
        }
    }

    /**
     * 工具调用等待人工确认（HITL 暂停）。
     *
     * <p>收到该事件后，本次 run 正常结束；同一会话的下一次调用必须携带对应的确认决定，
     * 否则 SDK 会直接抛出 {@code IllegalStateException}。
     *
     * @param runId   运行标识
     * @param pending 待确认的工具调用摘要
     */
    record ConfirmRequired(String runId, List<AgentPendingToolCall> pending)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.CONFIRM_REQUIRED;
        }
    }

    /**
     * 工具调用等待外部执行（外部执行工具暂停）。
     *
     * <p>收到该事件后本次 run 结束；下次调用必须携带对应的外部执行结果才能恢复。
     *
     * @param runId   运行标识
     * @param replyId SDK 请求回复标识，可为空
     * @param pending 等待外部执行的工具调用摘要
     */
    record ExternalExecutionRequired(
            String runId, String replyId, List<AgentPendingToolCall> pending)
            implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.EXTERNAL_EXECUTION_REQUIRED;
        }
    }

    /**
     * 正常结束。
     *
     * @param runId   运行标识
     * @param replyId SDK 回复标识，可为空
     * @param content 本次运行累计的正文，可为空
     */
    record End(String runId, String replyId, String content) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.END;
        }
    }

    /**
     * 执行失败或取消。
     *
     * @param runId   运行标识
     * @param code    稳定错误码，例如 {@code RUNTIME_ERROR}、{@code CANCELLED}
     * @param message 安全的用户可读信息，不含堆栈与密钥
     */
    record Error(String runId, String code, String message) implements AgentRuntimeEvent {
        @Override
        public Kind kind() {
            return Kind.ERROR;
        }
    }
}

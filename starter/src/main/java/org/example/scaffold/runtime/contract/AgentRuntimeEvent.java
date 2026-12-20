package org.example.scaffold.runtime.contract;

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

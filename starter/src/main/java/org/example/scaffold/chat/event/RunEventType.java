package org.example.scaffold.chat.event;

/**
 * SSE 事件类型：稳定契约，与 SDK 事件类解耦。
 *
 * <p>{@code wireName} 即 SSE {@code event:} 字段；终态事件（{@link #isTerminal()}）发送后服务端结束流。
 */
public enum RunEventType {

    /** Worker 领取并进入 RUNNING。 */
    RUN_STARTED("run_started", false),
    /** 思考增量。 */
    THINKING("thinking", false),
    /** 正文增量。 */
    CONTENT("content", false),
    /** 工具调用开始。 */
    TOOL_START("tool_start", false),
    /** 工具调用结束。 */
    TOOL_END("tool_end", false),
    /** 提示词注入（系统提示词、运行时 hint）。 */
    PROMPT("prompt", false),
    /** 一次模型调用前注入的上下文消息与工具清单。 */
    CONTEXT("context", false),
    /** 工具入参增量。 */
    TOOL_ARGS("tool_args", false),
    /** 工具结果增量。 */
    TOOL_RESULT("tool_result", false),
    /** 单次模型调用的 token 用量。 */
    USAGE("usage", false),
    /** 工具调用等待人工确认（HITL 暂停）。 */
    CONFIRM_REQUIRED("confirm_required", false),
    /** 工具调用等待外部执行（外部工具暂停）。 */
    EXTERNAL_EXECUTION_REQUIRED("external_execution_required", false),
    /** 正常完成终态。 */
    RUN_COMPLETED("run_completed", true),
    /** 失败终态。 */
    RUN_FAILED("run_failed", true),
    /** 取消终态。 */
    RUN_CANCELLED("run_cancelled", true);

    private final String wireName;
    private final boolean terminal;

    RunEventType(String wireName, boolean terminal) {
        this.wireName = wireName;
        this.terminal = terminal;
    }

    /** SSE event 名称。 */
    public String wireName() {
        return wireName;
    }

    /** 是否为终态事件。 */
    public boolean isTerminal() {
        return terminal;
    }
}
